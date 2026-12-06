package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * P4-M4.4-F3 (website, 20/11/2026): "tôi muốn nhận xe ngày 11 tháng 10 năm 2026" got the off-topic refusal from the
 * model, and "tôi có việc ngày 11/10/2026 … xe 4 chỗ" was asked for a pickup day although it named one (a past one).
 * The backend now reads the search and the written past day itself; the model only stands in for the stub below.
 */
class ChatSearchRecoveryTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneOffset.UTC);
    final AtomicReference<String> content = new AtomicReference<>();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"));
    HttpServer stub;
    RecommendationService recommendations;
    ChatService service;

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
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
        ChatSearchTestFacts.available(recommendations);
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(QwenChatModel.class),
            new AiDailyQuota(100, "10008888", true, Clock.systemUTC()), new ChatVehicleSearch(catalog, recommendations, CLOCK),
            new ChatTimings());
    }

    @AfterEach
    void stop() { stub.stop(0); }

    void modelSays(String intent, String reply) throws Exception {
        if (List.of("SEARCH_VEHICLES", "ASK_MISSING").contains(intent)) {
            var criteria = new LinkedHashMap<String, Object>();
            for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
                criteria.put(k, null);
            criteria.put("unresolvedFields", List.of());
            content.set(JSON.writeValueAsString(Map.of("intent", intent, "reply", reply, "criteria", criteria)));
        } else content.set(JSON.writeValueAsString(Map.of("intent", intent, "reply", reply, "citations", List.of())));
    }

    static String refusal() { return KB.find("K-G01").orElseThrow().answer(); }

    ChatService.Answer ask(String message) {
        return service.answer(renter, message, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    @Test
    void theWebsiteCaseAWrittenPastPickupMislabelledOffTopicIsASearch() throws Exception {
        modelSays("OUT_OF_SCOPE", refusal());
        var a = ask("tôi muốn nhận xe ngày 11 tháng 10 năm 2026");
        assertEquals("ASK_MISSING", a.intent());
        assertTrue(a.reply().startsWith("Ngày nhận 11/10/2026 đã qua; ngày nhận xe phải từ hôm nay (20/11/2026) trở đi."), a.reply());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), a.guards().toString());
        assertEquals("pickupDate", a.criteria().askedField());
        verifyNoInteractions(recommendations);
    }

    @Test
    void aFuturePickupMislabelledOffTopicIsTakenAndTheNextFieldAsked() throws Exception {
        modelSays("OUT_OF_SCOPE", refusal());
        var a = ask("tôi muốn nhận xe ngày 25 tháng 12 năm 2026");
        assertEquals("ASK_MISSING", a.intent());
        assertEquals("2026-12-25", a.criteria().pickupDate());
        assertEquals(ChatVehicleSearch.question(List.of("returnDate", "pickupBranchId"), active), a.reply());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));
    }

    @Test
    void theWebsiteCaseAPastDayTheModelLeftOutIsStillReported() throws Exception {
        modelSays("ASK_MISSING", "Bạn muốn nhận xe ngày nào?");
        var a = ask("tôi có việc ngày 11/10/2026 và vào ngày đó tôi muốn thuê xe hãy gợi ý cho tôi các xe 4 chỗ có thể thuê vào ngày hôm đấy");
        assertEquals("ASK_MISSING", a.intent());
        assertTrue(a.reply().startsWith("Ngày nhận 11/10/2026 đã qua"), a.reply());
        assertNull(a.criteria().pickupDate());
        assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), "the model already chose the search");
    }

    @Test
    void offTopicMessagesWithADateOrBranchStayOffTopic() throws Exception {
        modelSays("OUT_OF_SCOPE", refusal());
        for (String message : List.of("Thời tiết Đà Nẵng ngày 25/12/2026 thế nào?", "Ngày 25 tháng 12 năm 2026 là thứ mấy?")) {
            var a = ask(message);
            assertEquals("OUT_OF_SCOPE", a.intent(), message);
            assertEquals(refusal(), a.reply(), message);
            assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
        }
    }

    /** ACC-ALL A1: "xe" with a date is not a search unless the customer wants to get a vehicle. */
    @Test
    void offTopicMessagesAboutOtherVehiclesStayAsTheModelAnswered() throws Exception {
        var messages = List.of("Tôi muốn bán xe vào ngày 25/12/2026, KDrive có mua không?",
            "Xe buýt từ Đà Nẵng đi Hội An ngày 25/12/2026 chạy mấy giờ?", "Sửa xe ở Đà Nẵng ngày 25/12/2026 chỗ nào tốt?",
            "Rửa xe ngày 25 tháng 12 năm 2026 ở đâu rẻ?", "Kẹt xe ở Đà Nẵng ngày 25/12/2026 không?",
            "Đi xe từ Đà Nẵng ra Huế ngày 25/12/2026 mất bao lâu?", "Tôi cần mua xe cũ ngày 25/12/2026");
        for (String message : messages) {
            modelSays("OUT_OF_SCOPE", refusal());
            var refused = ask(message);
            // An in-domain word may turn the refusal into the "no information" reply (older guard); never into a search.
            assertTrue(List.of(refusal(), KB.fallbackReply()).contains(refused.reply()), message + " -> " + refused.reply());
            assertNull(refused.criteria() == null ? null : refused.criteria().pickupDate(), message);
            assertFalse(refused.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
            modelSays("ANSWER", KB.fallbackReply());
            var unknown = ask(message);
            assertNotEquals("ASK_MISSING", unknown.intent(), message);
            assertFalse(unknown.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
        }
        verifyNoInteractions(recommendations);
    }

    /** ACC-ALL A2 (live chat-v2 dev ni2-03): a yes/no question naming no criterion keeps the model's answer. */
    @Test
    void aRentalQuestionWithNoCriterionKeepsTheModelsNoInformationReply() throws Exception {
        for (String message : List.of("Có cho thuê xe theo giờ không?", "Bên mình có thuê xe tháng không?", "Tìm xe ở đâu trên web?")) {
            modelSays("ANSWER", KB.fallbackReply());
            var a = ask(message);
            assertEquals("ANSWER", a.intent(), message);
            assertEquals(KB.fallbackReply(), a.reply(), message);
            assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
        }
        verifyNoInteractions(recommendations);
    }

    @Test
    void aSeatCountOrANeedForACarWithADateIsStillASearch() throws Exception {
        for (String message : List.of("cần xe 7 chỗ cho 6 người ngày 25 tháng 12 năm 2026", "xe 4 chỗ ngày 25/12/2026 ở Đà Nẵng",
                "mình muốn lấy xe ngày 25/12/2026")) {
            modelSays("OUT_OF_SCOPE", refusal());
            var a = ask(message);
            assertEquals("ASK_MISSING", a.intent(), message);
            assertEquals("2026-12-25", a.criteria().pickupDate(), message);
            assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
        }
    }

    /** CHAT-ROUTING K2-L1/L2: "ô tô" is a car; another purpose for a vehicle stays as the model answered, seat count or not. */
    @Test
    void oToIsACarAndAnotherPurposeStaysAsTheModelAnswered() throws Exception {
        for (String message : List.of("Tôi cần thuê ô tô 7 chỗ ngày 25/12/2026", "mình muốn lấy oto ngày 25/12/2026",
                "Do xe nhà hỏng nên mình cần thuê xe 7 chỗ ngày 25/12/2026")) {
            modelSays("OUT_OF_SCOPE", refusal());
            var a = ask(message);
            assertEquals("ASK_MISSING", a.intent(), message);
            assertEquals("2026-12-25", a.criteria().pickupDate(), message);
            assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
        }
        for (String message : List.of("Tôi muốn bán chiếc xe 7 chỗ vào ngày 25/12/2026", "Mua ô tô cũ 7 chỗ ngày 25/12/2026 ở đâu?",
                "Sửa xe 7 chỗ ngày 25/12/2026 ở đâu tốt?", "Đi ô tô từ Đà Nẵng ra Huế ngày 25/12/2026 mất bao lâu?",
                "Xe khách 16 chỗ ngày 25/12/2026 chạy mấy giờ?")) {
            for (String reply : List.of(refusal(), KB.fallbackReply())) {
                modelSays(reply.equals(refusal()) ? "OUT_OF_SCOPE" : "ANSWER", reply);
                var a = ask(message);
                assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
                assertNotEquals("ASK_MISSING", a.intent(), message);
            }
        }
        // RT-CHAT-DAY-FREE: only the read-only day check may run before the trip is known; no full search.
        verify(recommendations, atLeast(0)).chatAvailable(any(), any());
        verifyNoMoreInteractions(recommendations);
    }

    /** CHAT-ROUTING K2-L3: the cancellation rules are part of the rental: "no information", never the off-topic refusal. */
    @Test
    void theCancellationRulesAreInTheRentalDomain() throws Exception {
        for (String message : List.of("Không tìm nữa, tôi chỉ muốn đọc quy định hủy.", "Phí hủy là bao nhiêu?",
                "Điều kiện hủy thế nào?")) {
            modelSays("OUT_OF_SCOPE", refusal());
            var a = ask(message);
            assertEquals("ANSWER", a.intent(), message);
            assertEquals(KB.fallbackReply(), a.reply(), message);
        }
        modelSays("OUT_OF_SCOPE", refusal());
        assertEquals(refusal(), ask("Ngày 25/12/2026 là thứ mấy?").reply(), "an off-topic question keeps the refusal");
    }

    /** CHAT-ROUTING L13 (browser K5d S3): a search under way, asking for the return branch. */
    static final ChatVehicleSearch.Session TRIP =
        new ChatVehicleSearch.Session("2026-12-01", "2026-12-04", "dn", null, 5, null, null, "returnBranchId");

    ChatService.Answer askIn(ChatVehicleSearch.Session session, String message) {
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    static List<Object> trip(ChatService.Answer a) {
        var c = a.criteria();
        return java.util.Arrays.asList(c.pickupDate(), c.returnDate(), c.pickupBranchId(), c.returnBranchId(), c.passengers());
    }

    @Test
    void aRevisionInsideASearchGoesOnWhenTheModelRefusesIt() throws Exception {
        modelSays("OUT_OF_SCOPE", refusal());
        var a = askIn(TRIP, "Đổi ngày nhận sang 02/12/2026 nhé");
        assertEquals("SEARCH_VEHICLES", a.intent(), a.reply());
        assertEquals(java.util.Arrays.asList("2026-12-02", "2026-12-04", "dn", "dn", 5), trip(a), "only the pickup day changes");
        assertNull(a.criteria().askedField());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), a.guards().toString());

        modelSays("ANSWER", KB.fallbackReply());
        var back = askIn(TRIP, "Mình đổi ngày trả thành 05/12/2026");
        assertEquals(java.util.Arrays.asList("2026-12-01", "2026-12-05", "dn", "dn", 5), trip(back), "the no-information reply too");
        assertTrue(back.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));

        modelSays("OUT_OF_SCOPE", refusal());
        // While the budget is asked, a return branch is not the asked field: it goes to the model, then is kept here.
        var askingBudget = new ChatVehicleSearch.Session("2026-12-01", "2026-12-04", "dn", "dn", 5, null, null, "budgetVndTotal");
        var branch = askIn(askingBudget, "Trả tại KDrive Đà Nẵng.");
        assertEquals(java.util.Arrays.asList("2026-12-01", "2026-12-04", "dn", "dn", 5), trip(branch));
        assertNull(branch.criteria().askedField());
        assertTrue(branch.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));

        modelSays("OUT_OF_SCOPE", refusal());
        var people = askIn(TRIP, "Đổi thành 3 người nhé");
        assertEquals(java.util.Arrays.asList("2026-12-01", "2026-12-04", "dn", "dn", 3), trip(people));

        modelSays("OUT_OF_SCOPE", refusal());
        var both = askIn(TRIP, "Đổi lịch: nhận 02/12/2026, trả 06/12/2026");
        assertEquals(java.util.Arrays.asList("2026-12-02", "2026-12-06", "dn", "dn", 5), trip(both), "two days: pickup, then return");

        // L13 live (qwen3:8b): the model gave the on-behalf refusal to the browser S3 message itself.
        modelSays("OUT_OF_SCOPE", KB.find("K-G02").orElseThrow().answer());
        var onBehalf = askIn(TRIP, "Đổi ngày nhận sang 02/12/2026 nhé.");
        assertEquals("SEARCH_VEHICLES", onBehalf.intent(), onBehalf.reply());
        assertEquals(java.util.Arrays.asList("2026-12-02", "2026-12-04", "dn", "dn", 5), trip(onBehalf));
        assertTrue(onBehalf.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));
        verify(recommendations, times(6)).recommendChat(eq(renter), any(), eq(false));
    }

    @Test
    void theModelsOnBehalfRefusalStandsOutsideAPlainRevision() throws Exception {
        String onBehalf = KB.find("K-G02").orElseThrow().answer();
        for (String message : List.of("Đổi ngày nhận sang 02/12/2026 nhé", "Mình muốn nhận xe ngày 25/12/2026")) {
            modelSays("OUT_OF_SCOPE", onBehalf);
            var a = ask(message);
            assertEquals(onBehalf, a.reply(), "no search under way: " + message);
            assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
        }
        for (String message : List.of("Đổi giúp mình ngày nhận 02/12/2026 trong đơn nhé?", "Ngày 02/12/2026 nhé")) {
            modelSays("OUT_OF_SCOPE", onBehalf);
            var a = askIn(TRIP, message);
            assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message);
            assertFalse(List.of("ASK_MISSING", "SEARCH_VEHICLES").contains(a.intent()), message);
        }
        verifyNoInteractions(recommendations);
    }

    @Test
    void aRefusedMessageThatIsNotAPlainRevisionKeepsTheModelsReply() throws Exception {
        var messages = List.of("Ngày nhận 02/12/2026 có được không?", "Không, ngày nhận 02/12/2026",
            "Thời tiết Đà Nẵng ngày nhận 02/12/2026 đẹp lắm", "Mình muốn bán xe ngày nhận 02/12/2026",
            "Ngày 02/12/2026 nhé", "Đơn của tôi nhận ngày 02/12/2026");
        for (String message : messages) {
            for (String reply : List.of(refusal(), KB.fallbackReply())) {
                modelSays(reply.equals(refusal()) ? "OUT_OF_SCOPE" : "ANSWER", reply);
                var a = askIn(TRIP, message);
                assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), message + " " + a.guards());
                assertFalse(List.of("ASK_MISSING", "SEARCH_VEHICLES").contains(a.intent()), message + " -> " + a.intent());
                assertNotEquals("2026-12-02", a.criteria() == null ? null : a.criteria().pickupDate(), message);
            }
        }
        modelSays("OUT_OF_SCOPE", refusal());
        var stop = askIn(TRIP, "Thôi không tìm nữa, nhận 02/12/2026 cũng không cần");
        assertFalse(stop.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), "a stop is never revised into a search");
        modelSays("OUT_OF_SCOPE", refusal());
        var alone = ask("Đổi ngày nhận sang 02/12/2026 nhé");
        assertEquals(refusal(), alone.reply(), "without a search under way the model's reply stands");
        assertFalse(alone.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));
        verifyNoInteractions(recommendations);
    }

    @Test
    void aRulesQuestionAboutCarsIsNotTurnedIntoASearch() throws Exception {
        modelSays("OUT_OF_SCOPE", refusal());
        var a = ask("Xe 7 chỗ thuê ngày 25/12/2026 có cần đặt cọc không?");
        assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), a.guards().toString());
        assertNotEquals("ASK_MISSING", a.intent());
        verifyNoInteractions(recommendations);
    }
}
