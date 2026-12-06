package com.carrental;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.parser.ScriptedCriteriaParser;
import com.carrental.modules.user.service.AccountService;
import com.carrental.security.TokenService;
import java.time.*;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * C1.1 over HTTP with the default allowance (10 questions a day since 04/12/2026): a scripted criteria reader answers through the
 * production criteria contract. Proves the 429 contract the client relies on and that refused or failed calls are free.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.jwt-secret=ai-daily-quota-test-secret-at-least-32-bytes",
    "app.ai-criteria-provider=none",
    "app.seed-enabled=true", "app.seed-password=AiQuotaOnly123!",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@Import(AiDailyQuotaHttpTest.Config.class)
class AiDailyQuotaHttpTest {
    static final Instant NOW = Instant.parse("2026-11-11T03:00:00Z"); // 10:00 in Vietnam
    static final String FAILING = "Câu này làm provider trả 500.";
    static final List<String> PROVIDER_REQUESTS = new CopyOnWriteArrayList<>();

    @TestConfiguration static class Config {
        @Bean @Primary Clock quotaClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean ScriptedCriteriaParser scriptedReader(AiProviderCapacity capacity, AiDiagnostics diagnostics) {
            return new ScriptedCriteriaParser(call -> {
                PROVIDER_REQUESTS.add(call.toString());
                return FAILING.equals(call.text()) ? new ScriptedCriteriaParser.Response(500, null)
                    : ScriptedCriteriaParser.Response.ok("{\"decision\":\"OUT_OF_SCOPE\"}");
            }, capacity, diagnostics);
        }
    }

    @DynamicPropertySource static void database(DynamicPropertyRegistry r) { AssistantReviewQuoteFlowSupport.database(r, "ai_daily_quota"); }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;

    @Test void tenAnsweredQuestionsThenA429WithCodeResetTimeAndSampleHotline() {
        var flow = new AssistantReviewQuoteFlowSupport(http, jdbc, tokens, accounts);
        // Free: refused input, wrong role, and a provider failure.
        assertEquals(400, flow.parse("demo-user", "Gọi 0901234567").getStatusCode().value());
        assertEquals(403, flow.parse("demo-staff-dn", "Thuê xe").getStatusCode().value());
        assertEquals(503, flow.parse("demo-user", FAILING).getStatusCode().value());
        assertEquals(1, PROVIDER_REQUESTS.size());
        // C1.2: reading the allowance needs a USER token and never uses a question.
        assertEquals(401, quota(flow, null).getStatusCode().value());
        assertEquals(403, quota(flow, "demo-staff-dn").getStatusCode().value());
        assertEquals(403, quota(flow, "demo-admin").getStatusCode().value());
        for (int i = 0; i < 3; i++) assertQuota(flow, 0, 10);

        for (int i = 1; i <= 10; i++) {
            var answered = flow.parse("demo-user", "Câu hỏi số " + i);
            assertEquals(200, answered.getStatusCode().value(), "question " + i);
            assertEquals("OUT_OF_SCOPE", answered.getBody().path("status").asText());
        }
        assertEquals(11, PROVIDER_REQUESTS.size());
        assertQuota(flow, 10, 0);

        var refused = flow.parse("demo-user", "Câu hỏi số 11");
        assertEquals(429, refused.getStatusCode().value());
        var body = refused.getBody();
        assertEquals("AI_DAILY_LIMIT", body.path("code").asText());
        assertEquals(10, body.path("limit").asInt());
        assertEquals(0, body.path("remaining").asInt());
        assertEquals("2026-11-11T17:00:00Z", body.path("resetAt").asText());
        assertEquals("10008888", body.path("hotline").path("number").asText());
        assertTrue(body.path("hotline").path("sample").asBoolean());
        assertTrue(body.path("message").asText().contains("10008888 (số mẫu dùng cho bản demo)"), body.toString());
        assertEquals(11, PROVIDER_REQUESTS.size(), "The refused question must not reach the model");
        for (String forbidden : List.of("demo-user", "Bearer"))
            assertFalse(body.toString().contains(forbidden), "429 body must not echo account data: " + forbidden);
        assertQuota(flow, 10, 0);
    }

    org.springframework.http.ResponseEntity<com.fasterxml.jackson.databind.JsonNode> quota(AssistantReviewQuoteFlowSupport flow, String accountId) {
        return http.exchange("/api/v1/ai/quota", org.springframework.http.HttpMethod.GET,
            new org.springframework.http.HttpEntity<>(flow.headers(accountId)), com.fasterxml.jackson.databind.JsonNode.class);
    }

    void assertQuota(AssistantReviewQuoteFlowSupport flow, int used, int remaining) {
        var response = quota(flow, "demo-user");
        assertEquals(200, response.getStatusCode().value());
        var body = response.getBody();
        assertEquals(10, body.path("limit").asInt());
        assertEquals(used, body.path("used").asInt());
        assertEquals(remaining, body.path("remaining").asInt());
        assertEquals("2026-11-11T17:00:00Z", body.path("resetAt").asText());
        assertEquals("10008888", body.path("hotline").path("number").asText());
        assertTrue(body.path("hotline").path("sample").asBoolean());
    }
}
