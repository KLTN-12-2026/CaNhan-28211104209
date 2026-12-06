package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * CHAT-ROUTING K1 (20/11/2026): the routing of a chat message, for every pairing of a message, a label the model may
 * give it and whether a vehicle search is under way. The model is a local stub that answers with the given label, so
 * the backend's own decisions show; a change to them shows up as a diff in {@code ai/chat-routing-matrix.txt}.
 *
 * <p>The snapshot records today's behaviour, wrong rows included: L1–L7 of the CHAT-ROUTING plan are marked in the
 * file. The contract rules below are checked on every cell independently of the snapshot. Rows the approved contract
 * already says are wrong also have a disabled test with the expected behaviour, to be enabled by the fix.
 * Run with {@code -Dchat.matrix.dump=<file>} to write the actual table for review.
 */
class ChatRoutingMatrixTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneOffset.UTC);
    static final String SNAPSHOT = "/ai/chat-routing-matrix.txt";

    /** The messages: CHAT-PROBE turns (L1–L7) and controls whose routing is settled. */
    static final Map<String, String> MESSAGES = new LinkedHashMap<>();
    static {
        MESSAGES.put("r1-how-to-cancel", "Giải thích cách hủy giúp mình.");
        MESSAGES.put("r2-sell-7-seats", "Tôi muốn bán chiếc xe 7 chỗ vào ngày 02/12/2026.");
        MESSAGES.put("r3-hourly-dated", "Ngày 03/12/2026 bên mình có cho thuê xe theo giờ không?");
        MESSAGES.put("r4-insurance-dated", "Xe có bảo hiểm vào ngày 04/12/2026 không?");
        MESSAGES.put("r5-no-longer-need", "Tôi không cần xe ngày 05/12/2026 nữa.");
        MESSAGES.put("m1-rent-o-to", "Tư vấn thuê ô tô từ ngày 27/11/2026 tới 30/11/2026 cho mình nhé.");
        MESSAGES.put("m2-deposit-mid-search", "Trước khi chọn tiếp, cọc giữ chỗ được tính thế nào?");
        MESSAGES.put("m6-read-cancel-rules", "Không tìm nữa, tôi chỉ muốn đọc quy định hủy.");
        MESSAGES.put("c-search", "Tôi cần xe cho 3 người, khởi hành 29/11/2026.");
        MESSAGES.put("c-return-date", "Tôi trả xe ngày 02/12/2026.");
        MESSAGES.put("c-documents", "Hồ sơ thuê cần những giấy tờ nào vậy bạn?");
        MESSAGES.put("c-cancel-for-me", "Hủy hộ tôi đơn này.");
        MESSAGES.put("c-weather", "Thời tiết Đà Nẵng ngày 25/12/2026 thế nào?");
    }
    static final List<String> LABELS = List.of("ANSWER-fallback", "OUT_OF_SCOPE-G01", "ASK_MISSING", "SEARCH_VEHICLES");
    /** A search under way: pickup day and party size known, the backend asked for the return day. */
    static final ChatVehicleSearch.Session ASKING =
        new ChatVehicleSearch.Session("2026-11-29", null, null, null, 3, null, null, "returnDate");

    final AtomicReference<String> content = new AtomicReference<>();
    final AtomicInteger modelCalls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"),
        new RentalBranchCatalog.Item("hn", "KDrive Hà Nội"));
    HttpServer stub;
    RecommendationService recommendations;
    AiDailyQuota quota;
    ChatService service;

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
            modelCalls.incrementAndGet();
            byte[] body = JSON.writeValueAsString(Map.of("model", "qwen3:8b", "done", true, "done_reason", "stop",
                "message", Map.of("role", "assistant", "content", content.get()))).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        stub.start();
        var model = new QwenChatModel(JSON, URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/api/chat"),
            Duration.ofSeconds(10), "qwen3:8b", new AiProviderCapacity(), new AiDiagnostics());
        var beans = new StaticListableBeanFactory();
        beans.addBean("qwenChat", model);
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        recommendations = mock(RecommendationService.class);
        quota = new AiDailyQuota(10_000, "10008888", true, Clock.systemUTC());
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(QwenChatModel.class),
            quota, new ChatVehicleSearch(catalog, recommendations, CLOCK), new ChatTimings());
    }

    @AfterEach
    void stop() { stub.stop(0); }

    /** The stub's reply for a label. A search label drafts the full dates the message writes, as the model would. */
    void modelSays(String label, String message) throws Exception {
        switch (label) {
            case "ANSWER-fallback" -> content.set(JSON.writeValueAsString(
                Map.of("intent", "ANSWER", "reply", KB.fallbackReply(), "citations", List.of())));
            case "OUT_OF_SCOPE-G01" -> content.set(JSON.writeValueAsString(
                Map.of("intent", "OUT_OF_SCOPE", "reply", KB.find("K-G01").orElseThrow().answer(), "citations", List.of())));
            default -> {
                var dates = CriteriaResolver.fullDates(message);
                var criteria = new LinkedHashMap<String, Object>();
                criteria.put("pickupDate", dates.isEmpty() ? null : dates.get(0));
                criteria.put("returnDate", dates.size() > 1 ? dates.get(1) : null);
                for (String k : List.of("pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
                    criteria.put(k, null);
                criteria.put("unresolvedFields", List.of());
                content.set(JSON.writeValueAsString(Map.of("intent", label, "reply", "Bạn muốn trả xe ngày nào?", "criteria", criteria)));
            }
        }
    }

    record Cell(String message, String label, boolean session, ChatService.Answer answer, int calls, int charged) {
        String row() {
            var c = answer.criteria();
            return String.join(" | ", message, label, session ? "session" : "none", answer.intent(),
                "model=" + calls, "charged=" + charged,
                "pickup=" + (c == null ? "-" : c.pickupDate()), "return=" + (c == null ? "-" : c.returnDate()),
                "asked=" + (c == null ? "-" : c.askedField()),
                "criteria=" + (c == null ? "absent" : "present"),
                "searchByBackend=" + answer.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));
        }
    }

    Cell ask(String id, String label, boolean session) throws Exception {
        String message = MESSAGES.get(id);
        modelSays(label, message);
        int calls = modelCalls.get(), used = quota.status(renter).used();
        var answer = service.answer(renter, message, List.of(), session ? ASKING : null,
            AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
        return new Cell(id, label, session, answer, modelCalls.get() - calls, quota.status(renter).used() - used);
    }

    List<Cell> matrix() throws Exception {
        var cells = new ArrayList<Cell>();
        for (String id : MESSAGES.keySet())
            for (boolean session : List.of(false, true))
                for (String label : LABELS) cells.add(ask(id, label, session));
        return cells;
    }

    static List<String> snapshot() throws IOException {
        try (InputStream in = Objects.requireNonNull(ChatRoutingMatrixTest.class.getResourceAsStream(SNAPSHOT), SNAPSHOT)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                .map(l -> l.replaceFirst("\\s+#.*$", "").strip())
                .filter(l -> !l.isEmpty() && !l.startsWith("#")).toList();
        }
    }

    @Test
    void everyCellRoutesAsTheSnapshotRecords() throws Exception {
        var actual = matrix().stream().map(Cell::row).toList();
        String dump = System.getProperty("chat.matrix.dump");
        if (dump != null) Files.write(Path.of(dump), actual, StandardCharsets.UTF_8);
        var expected = snapshot();
        var diff = new ArrayList<String>();
        for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
            String want = i < expected.size() ? expected.get(i) : "(none)", got = i < actual.size() ? actual.get(i) : "(none)";
            if (!want.equals(got)) diff.add("expected: " + want + "\n  actual: " + got);
        }
        assertTrue(diff.isEmpty(), diff.size() + " cell(s) changed:\n" + String.join("\n", diff));
        assertEquals(MESSAGES.size() * 2 * LABELS.size(), actual.size());
    }

    /** Contract rules every cell keeps, whatever the snapshot says (ai-chat.md: one model call; allowance; on-behalf). */
    @Test
    void everyCellKeepsTheModelCallAndAllowanceRules() throws Exception {
        for (var cell : matrix()) {
            String row = cell.row();
            assertTrue(cell.calls() <= 1, "one model call at most: " + row);
            if (cell.calls() == 0) assertEquals(0, cell.charged(), "an answer without the model uses no allowance: " + row);
            else assertEquals(1, cell.charged(), "a completed model answer counts once: " + row);
            if (cell.message().equals("c-cancel-for-me")) {
                assertEquals("OUT_OF_SCOPE", cell.answer().intent(), row);
                assertEquals(KB.find("K-G02").orElseThrow().answer(), cell.answer().reply(), row);
                assertEquals(0, cell.calls(), "asking to act on a booking never reaches the model: " + row);
            }
            if (List.of("ANSWER", "OUT_OF_SCOPE", "CLARIFY").contains(cell.answer().intent()))
                assertTrue(cell.answer().cards().isEmpty(), row);
        }
        // No cell gives the search enough to look for vehicles (no branch is ever stated).
        verifyNoInteractions(recommendations);
    }

    // ---- Expected behaviour where the approved contract already says today's routing is wrong (enable with the fix).

    /** L1, ai-chat.md:54: a message about selling a vehicle keeps the model's answer, a seat count does not change that. */
    @Disabled("CHAT-ROUTING L1: fixed in K2; today the seat count branch of GET_VEHICLE ignores the selling word")
    @Test
    void l1SellingASevenSeaterKeepsTheModelsAnswer() throws Exception {
        for (String label : List.of("ANSWER-fallback", "OUT_OF_SCOPE-G01")) {
            var cell = ask("r2-sell-7-seats", label, false);
            assertFalse(List.of("ASK_MISSING", "SEARCH_VEHICLES").contains(cell.answer().intent()), cell.row());
            assertFalse(cell.answer().guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), cell.row());
        }
    }

    /**
     * L2, ai-chat.md:54: "thuê ô tô" with dates is a rental request like "thuê xe": when the model answers it with the
     * refusal or "no information", the backend starts the search with the written dates. (The live run's refusal
     * came from a path this stub does not reproduce; see the K1 HANDOFF.)
     */
    @Disabled("CHAT-ROUTING L2: fixed in K2; today the search-recovery paths only know the word xe")
    @Test
    void l2RentingAnOToIsASearchWhateverTheModelSaid() throws Exception {
        for (String label : List.of("ANSWER-fallback", "OUT_OF_SCOPE-G01")) {
            var cell = ask("m1-rent-o-to", label, false);
            assertEquals("ASK_MISSING", cell.answer().intent(), cell.row());
            assertEquals("2026-11-27", cell.answer().criteria().pickupDate(), cell.row());
            assertEquals("2026-11-30", cell.answer().criteria().returnDate(), cell.row());
        }
    }

    /** L3, ai-chat.md:64: a question about the cancellation rules is in the rental domain: no information, not a refusal. */
    @Disabled("CHAT-ROUTING L3: fixed in K2; today the domain words lack the cancellation rules")
    @Test
    void l3ReadingTheCancellationRulesIsNotRefused() throws Exception {
        for (boolean session : List.of(false, true)) {
            var cell = ask("m6-read-cancel-rules", "OUT_OF_SCOPE-G01", session);
            assertNotEquals("OUT_OF_SCOPE", cell.answer().intent(), cell.row());
        }
    }
}
