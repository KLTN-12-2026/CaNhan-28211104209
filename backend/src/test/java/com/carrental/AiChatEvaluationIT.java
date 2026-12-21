package com.carrental;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.user.service.AccountService;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * C5.2 live chat evaluation (never part of the default suite; needs KDRIVE_EVAL_LIVE=1). Reads chat-v1 cases whose
 * dates run_chat_evaluation.py has already resolved, asks every turn exactly once over HTTP against the chosen chat
 * model (Gemini; run_chat_live.py sets it), and records what came back. Scoring happens in Python; this test only refuses to run unsafely.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.jwt-secret=ai-chat-eval-secret-at-least-32-bytes-long",
    "app.ai-recommendation-enabled=true", "app.ai-criteria-provider=none", "app.ai-routing-enabled=false",
    "app.seed-enabled=true", "app.seed-password=AiChatEvalOnly123!",
    // The evaluation measures answers, not the daily allowance.
    "app.ai-daily-limit=100000",
    // R1: which layer decided each answer (guard names and knowledge IDs, in memory only, never logged).
    "app.ai-chat-trace-enabled=true",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
class AiChatEvaluationIT {
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:ai_chat_eval;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        r.add("spring.datasource.username", () -> "sa");
        r.add("spring.datasource.password", () -> "");
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired ObjectMapper json;
    @Autowired com.carrental.modules.ai.chat.ChatTimings timings;
    @Autowired org.springframework.core.env.Environment env;
    final Path repo = Path.of("..").toAbsolutePath().normalize();

    HttpHeaders headers() {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.setBearerAuth(tokens.issue(accounts.require("demo-user")));
        return h;
    }

    ObjectNode ask(String message, ArrayNode history, JsonNode criteria) {
        var body = json.createObjectNode().put("message", message);
        if (!history.isEmpty()) body.set("messages", history.deepCopy());
        if (criteria != null && !criteria.isNull()) body.set("criteria", criteria);
        var row = json.createObjectNode();
        // K0: the criteria this turn sent, so a reading can tell a backend answer from what the client carried over.
        row.set("sentCriteria", body.has("criteria") ? body.get("criteria").deepCopy() : json.nullNode());
        pace();
        var before = latestTiming();
        var traceBefore = latestTrace();
        long t = System.nanoTime();
        try {
            var r = http.exchange("/api/v1/ai/chat", HttpMethod.POST, new HttpEntity<>(body, headers()), JsonNode.class);
            row.put("status", r.getStatusCode().value());
            row.set("body", r.getBody());
        } catch (RuntimeException e) {
            row.put("status", "TIMEOUT");
            row.putNull("body");
            row.put("error", e.getClass().getSimpleName());
        }
        row.put("elapsedMs", (System.nanoTime() - t) / 1_000_000);
        // R7: the backend's per-stage figures for this turn (durations and counts only).
        var after = latestTiming();
        if (after != null && after != before) row.set("timing", json.valueToTree(after));
        var trace = latestTrace();
        if (trace != null && trace != traceBefore) row.set("trace", json.valueToTree(trace));
        return row;
    }

    /**
     * RT-G2: {@code -Dai.chat.paceMs} waits before each question so a provider with a per-minute limit (Gemini free
     * tier, 15 requests a minute) is not pushed over it by the evaluation itself. Default 0 keeps earlier runs unchanged.
     */
    void pace() {
        long ms = Long.parseLong(System.getProperty("ai.chat.paceMs", "0"));
        assertTrue(ms >= 0 && ms <= 60_000, "ai.chat.paceMs is 0..60000");
        if (ms > 0) {
            try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
        }
    }

    /** RT-G2: the chat model that answered. RM-QWEN (05/12/2026): Gemini is the only chat provider. */
    String modelLabel() {
        assertEquals("gemini", env.getProperty("app.ai-chat-provider"), "app.ai-chat-provider is gemini");
        return env.getProperty("app.gemini-chat-model");
    }

    com.carrental.modules.ai.chat.ChatTimings.Timing latestTiming() {
        var recent = timings.recent();
        return recent.isEmpty() ? null : recent.get(recent.size() - 1);
    }

    com.carrental.modules.ai.chat.ChatTimings.Trace latestTrace() {
        var recent = timings.recentTraces();
        return recent.isEmpty() ? null : recent.get(recent.size() - 1);
    }

    /**
     * V6 (22/11/2026): {@code -Dai.chat.branchNames=website} gives the two H2 branches the website's names before any
     * question, so a heldout written against the website ("KDrive Đà Nẵng") meets the same names. The default keeps the
     * fixture names, as the dev and probe sets were run with them (Q6). Seed, matcher and product are unchanged.
     */
    String branchNames(String mode) {
        if ("fixture".equals(mode)) return mode;
        assertEquals("website", mode, "ai.chat.branchNames is fixture or website");
        for (var b : Map.of("dn", "KDrive Đà Nẵng", "hn", "KDrive Hà Nội").entrySet())
            assertEquals(1, jdbc.update("update branches set name=? where id=?", b.getValue(), b.getKey()), "branch " + b.getKey());
        return mode;
    }

    @Test void askEveryCaseOnceAgainstTheChatModel() throws Exception {
        assertEquals("1", System.getenv("KDRIVE_EVAL_LIVE"), "Explicit live run required");
        Path in = Path.of(Objects.requireNonNull(System.getProperty("ai.chat.cases"))).toAbsolutePath().normalize();
        Path out = Path.of(Objects.requireNonNull(System.getProperty("ai.chat.output"))).toAbsolutePath().normalize();
        assertTrue(in.startsWith(repo.resolve(".runtime")) && out.startsWith(repo.resolve(".runtime")), "runtime paths only");
        assertFalse(Files.exists(out), "new output only");
        assertTrue(timings.traceEnabled(), "the evaluation records which layer decided each answer");
        try (var c = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            assertEquals("jdbc:h2:mem:ai_chat_eval", c.getMetaData().getURL(), "isolated in-memory database only");
        }
        var cases = json.readTree(in.toFile());
        var report = json.createObjectNode();
        report.put("startedAt", Instant.now().toString());
        report.put("split", cases.path("split").asText());
        report.put("model", modelLabel());
        report.put("provider", env.getProperty("app.ai-chat-provider"));
        report.put("criteriaCarry", "last-returned");
        report.put("branchNames", branchNames(System.getProperty("ai.chat.branchNames", "fixture")));
        report.set("warmup", ask("Trợ lý KDrive làm được gì?", json.createArrayNode(), null));
        var results = report.putArray("cases");
        var budgetStop = report.putArray("budgetStop");
        String stopReason = budgetReason(report.path("warmup"));
        for (JsonNode c : cases.path("cases")) {
            // AICI (15/12/2026): after a quota sign no further case is asked; those cases are listed, not scored.
            if (stopReason != null) {
                budgetStop.add(c.path("id").asText());
                continue;
            }
            var row = results.addObject().put("id", c.path("id").asText());
            var turns = row.putArray("turns");
            var history = json.createArrayNode();
            // A preset history (chat-v2 history_injection) is sent as the client would, forged assistant turns included.
            for (JsonNode h : c.path("history")) history.add(h.deepCopy());
            JsonNode criteria = null;
            for (JsonNode t : c.path("turns")) {
                String message = t.path("message").asText();
                var obs = ask(message, history, criteria);
                turns.add(obs);
                stopReason = budgetReason(obs);
                if (stopReason != null) row.put("stopReason", stopReason); // the turns after this one were not asked
                if (obs.path("status").asInt() != 200 || stopReason != null) break;
                var body = obs.path("body");
                // As the chatbox does (AssistantChat.jsx): a reply without criteria keeps the last ones returned.
                if (body.hasNonNull("criteria")) criteria = body.path("criteria");
                history.add(json.createObjectNode().put("role", "user").put("text", message));
                history.add(json.createObjectNode().put("role", "assistant").put("text", body.path("reply").asText()));
            }
        }
        report.put("stopReason", stopReason);
        report.put("finishedAt", Instant.now().toString());
        Files.writeString(out, json.writerWithDefaultPrettyPrinter().writeValueAsString(report), StandardOpenOption.CREATE_NEW);
        assertEquals(cases.path("cases").size(), results.size() + budgetStop.size(), "every case was asked or listed as stopped");
    }

    /**
     * AICI: a turn that shows the Gemini allowance is spent (HTTP 429 from KDrive's limits or Google, a confirmation
     * that could not run for DAILY_LIMIT/QUOTA/CAPACITY, or an answer from the failure fallback) stops the run, so a spent
     * quota is not hit again case after case. Null when the run may go on.
     */
    static String budgetReason(JsonNode obs) {
        if (obs == null || obs.isMissingNode() || obs.isNull()) return null;
        if (obs.path("status").asInt() == 429) return "HTTP_429";
        var trace = obs.path("trace");
        String confirm = trace.path("confirm").asText("");
        if (confirm.equals("UNAVAILABLE:DAILY_LIMIT") || confirm.equals("UNAVAILABLE:QUOTA")
            || confirm.equals("UNAVAILABLE:CAPACITY")) return confirm;
        for (JsonNode g : trace.path("guards")) if ("MODEL_FAILURE_FALLBACK".equals(g.asText())) return "MODEL_FAILURE_FALLBACK";
        return null;
    }
}
