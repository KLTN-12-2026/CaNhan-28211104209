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
import com.carrental.modules.ai.parser.CriteriaResolver;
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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * TS1-CHATDATE (website, 29/11/2026): "helo" got "chưa có thông tin" and used a question of the allowance, and "tôi có
 * thể thuê xe cho ngày mai không, hãy cho tôi biết các xe tôi có thể thuê vào ngày mai" got "chưa có thông tin" because
 * the backend could not read "ngày mai". The model only stands in for the stub below; today is 20/11/2026 in Vietnam.
 */
class ChatRelativeDateTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    // 2026-11-19T18:30Z is already 20/11/2026 01:30 in Vietnam (still 19/11 in UTC).
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-19T18:30:00Z"), ZoneOffset.UTC);
    static final LocalDate TODAY = LocalDate.of(2026, 11, 20);
    static final String WEBSITE_CASE =
        "tôi có thể thuê xe cho ngày mai không , hãy cho tôi biết các xe tôi có thể thuê vào ngày mai";
    final AtomicReference<String> content = new AtomicReference<>();
    final AtomicReference<String> lastRequest = new AtomicReference<>();
    final AtomicInteger modelCalls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"));
    HttpServer stub;
    RecommendationService recommendations;
    AiDailyQuota quota;
    ChatService service;

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/chat", exchange -> {
            modelCalls.incrementAndGet();
            lastRequest.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = JSON.writeValueAsString(Map.of("model", "qwen3:4b", "done", true, "done_reason", "stop",
                "message", Map.of("role", "assistant", "content", content.get()))).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        stub.start();
        var model = new QwenChatModel(JSON, URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/api/chat"),
            Duration.ofSeconds(10), "qwen3:4b", new AiProviderCapacity(), new AiDiagnostics());
        var beans = new StaticListableBeanFactory();
        beans.addBean("qwenChat", model);
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        recommendations = mock(RecommendationService.class);
        quota = new AiDailyQuota(6, "10008888", true, CLOCK);
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(QwenChatModel.class),
            quota, new ChatVehicleSearch(catalog, recommendations, CLOCK), new ChatTimings());
    }

    @AfterEach
    void stop() { stub.stop(0); }

    void modelSays(String intent, String reply) throws Exception {
        content.set(JSON.writeValueAsString(Map.of("intent", intent, "reply", reply, "citations", List.of())));
    }

    ChatService.Answer ask(String message) {
        return service.answer(renter, message, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    static String read(String text) { return CriteriaResolver.withRelativeDates(text, TODAY); }

    @Test
    void relativeDaysAreWrittenAsTheVietnamDateTheyMean() {
        assertEquals("thuê xe ngày 21/11/2026", read("thuê xe ngày mai"));
        assertEquals("thuê xe ngày 21/11/2026", read("thuê xe Ngày Mai"));
        assertEquals("thue xe ngày 21/11/2026", read("thue xe ngay mai"));
        assertEquals("nhận xe sáng ngày 21/11/2026", read("nhận xe sáng mai"));
        assertEquals("nhận xe tối ngày 21/11/2026", read("nhận xe tối mai"));
        assertEquals("cần xe ngày 20/11/2026", read("cần xe hôm nay"));
        assertEquals("cần xe ngày 20/11/2026", read("cần xe ngày hôm nay"));
        assertEquals("cần xe ngày 20/11/2026", read("cần xe hom nay"));
        assertEquals("cần xe ngày 20/11/2026", read("cần xe bữa nay"));
        assertEquals("thuê xe ngày 20/11/2026", read("thuê xe ngay bây giờ"));
        assertEquals("trả xe ngày 22/11/2026", read("trả xe ngày kia"));
        assertEquals("trả xe ngày 22/11/2026", read("trả xe ngày mốt"));
        assertEquals("nhận xe ngày 19/11/2026", read("nhận xe hôm qua"));
        assertEquals(List.of("2026-11-20", "2026-11-22"), CriteriaResolver.fullDates(read("Tìm xe từ hôm nay đến ngày kia")));
    }

    @Test
    void theSameDaySaidTwiceIsReadOnce() {
        String rewritten = read(WEBSITE_CASE);
        assertEquals("tôi có thể thuê xe cho ngày 21/11/2026 không , hãy cho tôi biết các xe tôi có thể thuê vào hôm đó", rewritten);
        assertEquals(List.of("2026-11-21"), CriteriaResolver.fullDates(rewritten));
        assertEquals(List.of("2026-11-21"), CriteriaResolver.fullDates(read("ngày mai, sáng mai nhé")));
    }

    @Test
    void namesAndWordsThatOnlyLookLikeRelativeDaysAreLeftAlone() {
        for (String text : List.of("Thuê xe đi Mai Châu", "Chị Mai muốn thuê xe", "xe chở hoa mai", "mai mốt mình thuê xe",
                "thuê xe một ngày", "thue xe mot ngay", "thuê xe ngay mot ngay", "xe đời mới", "hôm nayy",
                "thuê xe ngày 25/12/2026", "mai"))
            assertEquals(text, read(text), text);
        assertNull(CriteriaResolver.withRelativeDates(null, TODAY));
        assertEquals("ngày mai", CriteriaResolver.withRelativeDates("ngày mai", null));
    }

    @Test
    void theWebsiteCaseTheModelLeftUnansweredStartsTheSearchForTomorrow() throws Exception {
        modelSays("ANSWER", KB.fallbackReply());
        var a = ask(WEBSITE_CASE);
        assertEquals("ASK_MISSING", a.intent(), a.reply());
        assertEquals("2026-11-21", a.criteria().pickupDate());
        assertNull(a.criteria().returnDate());
        assertEquals(ChatVehicleSearch.question(List.of("returnDate", "pickupBranchId"), active), a.reply());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), a.guards().toString());
        assertTrue(lastRequest.get().contains("21/11/2026"), "the model is given the date, not \"ngày mai\"");
        // RT-CHAT-DAY-FREE: only the read-only day check may run before the trip is known; no full search.
        verify(recommendations, atLeast(0)).chatAvailable(any(), any());
        verifyNoMoreInteractions(recommendations);
    }

    @Test
    void theModelOffTopicLabelOnATomorrowSearchIsOverruledToo() throws Exception {
        modelSays("OUT_OF_SCOPE", KB.find("K-G01").orElseThrow().answer());
        var a = ask("tôi muốn thuê xe ngày mai");
        assertEquals("ASK_MISSING", a.intent(), a.reply());
        assertEquals("2026-11-21", a.criteria().pickupDate());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));
    }

    @Test
    void yesterdayInASearchIsRefusedAsAPastPickupDay() throws Exception {
        modelSays("ANSWER", KB.fallbackReply());
        var a = ask("tôi muốn thuê xe hôm qua");
        assertEquals("ASK_MISSING", a.intent());
        assertTrue(a.reply().startsWith("Ngày nhận 19/11/2026 đã qua; ngày nhận xe phải từ hôm nay (20/11/2026) trở đi."), a.reply());
        assertNull(a.criteria().pickupDate());
    }

    @Test
    void anAnswerToTheAskedPickupDayReadsTomorrow() {
        var asked = new ChatVehicleSearch.Session(null, null, null, null, null, null, null, "pickupDate");
        var a = service.answer(renter, "ngày mai", List.of(), asked, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
        assertEquals("ASK_MISSING", a.intent(), a.reply());
        assertEquals("2026-11-21", a.criteria().pickupDate());
        assertEquals("returnDate", a.criteria().askedField());
        assertEquals(0, modelCalls.get(), "a plain answer to the asked field needs no model");
    }

    @Test
    void questionsThatAreNotAVehicleSearchKeepTheirWords() throws Exception {
        modelSays("ANSWER", KB.fallbackReply());
        for (var c : Map.of("Hủy đơn hôm nay có mất phí không?", "hôm nay", "Nhận xe ngày mai cần mang giấy tờ gì?", "ngày mai").entrySet()) {
            var a = ask(c.getKey());
            assertFalse(a.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND), c.getKey());
            assertNotEquals("ASK_MISSING", a.intent(), c.getKey());
            assertTrue(lastRequest.get().contains(c.getValue()), c.getKey() + " is sent as written");
            assertFalse(lastRequest.get().contains("20/11/2026") || lastRequest.get().contains("21/11/2026"), c.getKey());
        }
        modelSays("OUT_OF_SCOPE", KB.find("K-G01").orElseThrow().answer());
        var weather = ask("Thời tiết Hà Nội ngày mai thế nào?");
        assertEquals("OUT_OF_SCOPE", weather.intent());
        assertFalse(weather.guards().contains(ChatService.Guard.SEARCH_BY_BACKEND));
        verifyNoInteractions(recommendations);
    }

    @Test
    void greetingTyposAreGreetings() {
        for (String typo : List.of("helo", "Helo", "heloo shop", "hellu", "hallo", "Hii", "hi ad", "heyy", "aloo", "chaooo bạn",
                "Helo trợ lý ơi"))
            assertTrue(ChatService.noMainIdea(typo), typo);
        for (String question : List.of("helo, xe 7 chỗ giá bao nhiêu?", "hội an có chi nhánh không", "hiện có xe nào",
                "help mình đặt cọc", "Mai Châu", "hello xe"))
            assertFalse(ChatService.noMainIdea(question), question);
    }

    @Test
    void theWebsiteGreetingIsGuidedWithoutTheModelAndWithoutTheAllowance() {
        var a = ask("helo");
        assertEquals("CLARIFY", a.intent());
        assertEquals(ChatService.GUIDE_REPLY, a.reply());
        assertEquals(List.of(ChatService.Guard.NO_MAIN_IDEA), a.guards());
        assertEquals(0, modelCalls.get());
        assertEquals(6, quota.status(renter).remaining());
    }
}
