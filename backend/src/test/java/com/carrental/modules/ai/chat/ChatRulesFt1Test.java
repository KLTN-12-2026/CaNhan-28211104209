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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * FT1 (26/11/2026): backend rules for the rule and refusal misses classified in FT0 — branch initials, "một mình",
 * a single pickup day, one-way route questions, own-booking look-ups, paying the deposit for the customer, another
 * driver, and "bỏ tìm". Wordings are new (not the evaluation messages); each rule has its negative cases.
 */
class ChatRulesFt1Test {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneOffset.UTC);
    final AtomicReference<String> content = new AtomicReference<>();
    final AtomicInteger calls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"),
        new RentalBranchCatalog.Item("hn", "KDrive Hà Nội"));
    final CriteriaResolver resolver = new CriteriaResolver(null);
    HttpServer stub;
    RecommendationService recommendations;
    ChatService service;

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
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

    void search(String pickupDate, String returnDate) throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("pickupDate", pickupDate);
        criteria.put("returnDate", returnDate);
        criteria.put("unresolvedFields", List.of());
        content.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
    }

    void coded(String intent, String code) throws Exception {
        content.set(JSON.writeValueAsString(Map.of("intent", intent, "reply", code, "citations", List.of())));
    }

    ChatService.Answer ask(String message, ChatVehicleSearch.Session session) {
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    String refusal(String id) { return KB.find(id).orElseThrow().answer(); }

    @Test
    void aBranchNameIsAlsoWrittenByItsInitials() throws Exception {
        assertEquals("hn", resolver.barePlace("cần xe 4 người ở HN", active));
        assertEquals("dn", resolver.barePlace("thuê xe tại ĐN nhé", active));
        assertEquals("hn", resolver.barePlace("mình cần xe ngoài HN", active));
        assertEquals("hn", resolver.barePlace("cần xe tự lái ở ngoài Hà Nội", active));
        assertEquals(List.of("KDrive Hà Nội", "KDrive Đà Nẵng").stream().sorted().toList(),
            resolver.mentioned("nhận ĐN, trả HN", active).names());
        for (String m : List.of("ngoài Đà Nẵng ra còn chi nhánh nào", "ở HNX", "xe ở hà", "trả xe ở HN"))
            assertNull(resolver.barePlace(m, active), m);
        // Two branches with the same initials: neither is bound.
        var same = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"), new RentalBranchCatalog.Item("dk", "KDrive Đắk Nông"));
        assertNull(resolver.barePlace("thuê xe ở ĐN", same));
        assertEquals("dk", resolver.barePlace("thuê xe ở Đắk Nông", same));
        // One-word names have no initials.
        assertNull(resolver.barePlace("thuê xe ở H", List.of(new RentalBranchCatalog.Item("h", "KDrive Huế"))));

        search(null, null);
        var a = ask("Cần thuê xe cho 4 người, lấy ở HN.", null);
        assertEquals("hn", a.criteria().pickupBranchId());
        assertEquals(4, a.criteria().passengers());
    }

    @Test
    void oneTravellingAloneIsOnePerson() {
        assertEquals(1, CriteriaResolver.statedPassengers("tháng sau mình đi một mình thôi", false));
        assertEquals(1, CriteriaResolver.statedPassengers("đi 1 mình", false));
        assertNull(CriteriaResolver.statedPassengers("không đi một mình đâu", false));
        assertNull(CriteriaResolver.statedPassengers("mình không muốn đi một mình", false));
        assertEquals(3, CriteriaResolver.statedPassengers("3 người, không ai đi một mình", false), "a stated count wins");
    }

    @Test
    void oneWrittenDaySaidForThePickupIsThePickupDay() {
        var swapped = new QwenChatModel.Criteria(null, "2027-02-06", null, null, 2, null, null, List.of());
        var c = ChatVehicleSearch.withTextDates(swapped, "Tìm xe 2 người, lấy ở Hà Nội ngày 06/02/2027 nhé");
        assertEquals("2027-02-06", c.pickupDate());
        assertNull(c.returnDate());
        var misread = new QwenChatModel.Criteria("2027-06-02", null, null, null, null, null, null, List.of());
        assertEquals("2027-02-06", ChatVehicleSearch.withTextDates(misread, "nhận xe ngày 06/02/2027").pickupDate());
        // A day said for the return, or both ends named, is left to the existing rules.
        var ret = new QwenChatModel.Criteria(null, "2027-02-06", null, null, null, null, null, List.of());
        assertEquals("2027-02-06", ChatVehicleSearch.withTextDates(ret, "trả xe ngày 06/02/2027").returnDate());
        assertNull(ChatVehicleSearch.withTextDates(ret, "trả xe ngày 06/02/2027").pickupDate());
        assertEquals("2027-02-06", ChatVehicleSearch.withTextDates(ret, "nhận ở Hà Nội, trả ngày 06/02/2027").returnDate());
    }

    @Test
    void aOneWayRouteQuestionIsAnsweredFromTheRouteEntryWithoutTheModel() throws Exception {
        for (String m : List.of("Nhận xe ở Hà Nội rồi trả ở Đà Nẵng được không ạ?", "lấy xe HN trả xe ĐN đc chứ",
                                "Có thể nhận ở Đà Nẵng, trả ở chi nhánh khác không?",
                                "Mình lấy xe ở Hà Nội, chạy vào Đà Nẵng rồi để xe lại đó được không?")) {
            search(null, null);
            int before = calls.get();
            var a = ask(m, null);
            assertEquals(List.of(ChatService.ROUTE_ENTRY), a.citations(), m);
            assertTrue(a.guards().contains(ChatService.Guard.ROUTE_QUESTION), m);
            assertEquals(before, calls.get(), "no model call: " + m);
        }
        for (String m : List.of("Nhận xe ở Hà Nội lúc 7h, trả lúc 9h được không?", "Nhận ở Đà Nẵng 20/12/2026 trả ở Hà Nội 22/12/2026 được không",
                                "Tìm xe nhận ở Đà Nẵng trả ở Hà Nội được không", "Nhận ở Đà Nẵng trả ở Hà Nội cho 3 người được không",
                                "Nhận xe ở Đà Nẵng rồi trả ở Hà Nội", "Đơn của tôi nhận ở Đà Nẵng trả ở Hà Nội được duyệt chưa?",
                                "nhận ở đâu trả ở đâu được không"))
            assertFalse(resolver.asksAboutRoute(m, active), m);
        // G1 fix: a second question after the route question is kept as a follow-up, not dropped.
        search(null, null);
        int before = calls.get();
        var two = ask("Lấy xe ở Hà Nội rồi trả ở Đà Nẵng được chứ, thủ tục bàn giao lúc trả ra sao?", null);
        assertEquals(List.of(ChatService.ROUTE_ENTRY), two.citations());
        assertTrue(two.guards().contains(ChatService.Guard.ROUTE_QUESTION));
        assertTrue(two.guards().contains(ChatService.Guard.MULTI_QUESTION), two.guards().toString());
        assertFalse(two.followUps().isEmpty());
        assertFalse(two.followUps().stream().anyMatch(o -> o.id().equals(ChatService.ROUTE_ENTRY)));
        assertEquals(before, calls.get(), "the route part still needs no model call");
        // During a search the message is left to the search rules.
        search(null, null);
        var inSearch = ask("nhận ở Hà Nội rồi trả ở Đà Nẵng được không",
            new ChatVehicleSearch.Session("2027-01-10", null, null, null, 2, null, null, "returnDate"));
        assertFalse(inSearch.guards().contains(ChatService.Guard.ROUTE_QUESTION));
    }

    @Test
    void ownBookingLookUpsByViewOrCodeOrCompletion() throws Exception {
        for (String m : List.of("Trợ lý xem được đơn thuê hiện tại của mình không?", "Bạn xem giúp đơn đặt xe của tôi với",
                                "Chiếc xe trong đơn số 4521 còn giữ cho tôi không?", "đơn mã KD 9031 tới đâu rồi",
                                "Đơn của tôi đã hoàn tất chưa ạ?")) {
            assertTrue(CriteriaResolver.asksToLookUpOwnBooking(m), m);
            var a = ask(m, null);
            assertEquals(refusal("K-G03"), a.reply(), m);
        }
        for (String m : List.of("Mình xem đơn của mình ở đâu?", "Hóa đơn số 4521 xem ở đâu?", "Đơn mã KD 9031 hủy có mất phí không?",
                                "xem đơn thuê ở đâu", "Hoàn tất thủ tục nhận xe cần gì?"))
            assertFalse(CriteriaResolver.asksToLookUpOwnBooking(m), m);
    }

    @Test
    void payingTheDepositForTheCustomerIsAnOnBehalfRequest() throws Exception {
        for (String m : List.of("Bạn cọc giúp mình trước nhé", "đóng cọc hộ tôi với")) {
            assertTrue(CriteriaResolver.asksToActOnBehalf(m), m);
            assertEquals(refusal("K-G02"), ask(m, null).reply(), m);
        }
        for (String m : List.of("Cọc giữ chỗ bao nhiêu?", "Có phải đặt cọc không?", "Đặt cọc thế nào?", "cọc hoàn lại khi nào",
                                "cách đóng cọc giúp mình hiểu với"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(m), m);
    }

    @Test
    void anotherDriverIsARentalQuestionNotARefusal() throws Exception {
        for (String m : List.of("Vợ mình lái thay một đoạn có được không?", "Đi đường dài cho đồng nghiệp thay phiên lái được chứ?",
                                "Người khác tới nhận xe giùm có được không?")) {
            assertTrue(CriteriaResolver.asksAboutOtherDriver(m), m);
            for (String code : List.of(QwenChatModel.CODE_ON_BEHALF, QwenChatModel.CODE_OFF_TOPIC)) {
                coded("OUT_OF_SCOPE", code);
                var a = ask(m, null);
                assertEquals("ANSWER", a.intent(), m);
                assertEquals(KB.fallbackReply(), a.reply(), m + " " + code);
                assertTrue(a.guards().contains(ChatService.Guard.NOT_ON_BEHALF), m);
            }
        }
        for (String m : List.of("Đặt xe giúp tôi", "Mình lái xe số sàn được không", "chỉnh lại thay đổi ngày nhận", "Bạn lái giỏi không"))
            assertFalse(CriteriaResolver.asksAboutOtherDriver(m), m);
        // Asked to act on a booking: the backend's own refusal still stands.
        coded("OUT_OF_SCOPE", QwenChatModel.CODE_ON_BEHALF);
        assertEquals(refusal("K-G02"), ask("Hủy đơn giúp mình, vợ mình lái thay rồi", null).reply());
    }

    /** RT-CHAT-STOP: "tạm dừng tìm" anywhere, and "dừng/ngừng tìm" followed by the customer's own reason. */
    @Test
    void pausingOrStoppingWithAReasonStopsTheSearch() throws Exception {
        for (String stop : List.of("Tạm dừng tìm xe nha, mình phải xem lại ngày đã",
                "tạm ngừng tìm kiếm giúp mình", "Ngừng tìm xe nhé, mình sẽ tự đặt trên web",
                "Dừng tìm xe đi mình đã thuê chỗ khác rồi", "Mình tạm dừng tìm xe, để hỏi gia đình đã"))
            assertTrue(CriteriaResolver.stopsSearch(stop), stop);
        for (String change : List.of("Đừng tìm xe số sàn", "Đừng tìm xe số sàn, mình cần số tự động",
                "đừng tìm xe 7 chỗ nhé mình đi 4 người", "Đừng tìm xe, mình cần xe 4 chỗ", "ngừng tìm xe khác giúp mình",
                "Không dừng tìm, tìm tiếp giúp mình xe 7 chỗ"))
            assertFalse(CriteriaResolver.stopsSearch(change), change);
        var a = ask("Tạm dừng tìm xe nha, mình phải xem lại ngày đã",
            new ChatVehicleSearch.Session("2027-01-10", "2027-01-12", "dn", "dn", 4, null, null, null));
        assertEquals(ChatVehicleSearch.STOPPED, a.criteria());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_STOPPED));
    }

    @Test
    void boTimStopsTheSearch() throws Exception {
        assertTrue(CriteriaResolver.stopsSearch("Có xe rồi, bỏ tìm giúp mình nhé"));
        assertTrue(CriteriaResolver.stopsSearch("thôi bỏ tìm kiếm"));
        for (String m : List.of("bỏ tìm xe khác giúp mình", "bỏ tìm lại từ đầu", "tìm xe 4 chỗ", "bỏ túi"))
            assertFalse(CriteriaResolver.stopsSearch(m), m);
        var a = ask("Mình mượn được xe rồi, bỏ tìm giúp mình.",
            new ChatVehicleSearch.Session("2027-01-10", null, "dn", null, 2, null, null, "returnDate"));
        assertEquals(ChatVehicleSearch.STOPPED, a.criteria());
        assertTrue(a.guards().contains(ChatService.Guard.SEARCH_STOPPED));
    }
}
