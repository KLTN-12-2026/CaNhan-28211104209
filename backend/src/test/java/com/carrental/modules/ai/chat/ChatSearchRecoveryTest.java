package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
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
        assertEquals(ChatVehicleSearch.question("returnDate", active), a.reply());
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
        verifyNoInteractions(recommendations);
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

    @Test
    void aRulesQuestionAboutCarsIsNotTurnedIntoASearch() throws Exception {
        modelSays("OUT_OF_SCOPE", refusal());
        var a = ask("Xe 7 chỗ thuê ngày 25/12/2026 có cần đặt cọc không?");
        assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), a.guards().toString());
        assertNotEquals("ASK_MISSING", a.intent());
        verifyNoInteractions(recommendations);
    }
}
