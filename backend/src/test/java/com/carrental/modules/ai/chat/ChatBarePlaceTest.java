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

/** L15: a branch named as a bare place ("ở đà nẵng") is the pickup branch when the model leaves both ends empty. */
class ChatBarePlaceTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneOffset.UTC);
    final AtomicReference<String> content = new AtomicReference<>();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"), new RentalBranchCatalog.Item("hn", "KDrive Hà Nội"));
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

    /** The model's search draft: the given day and branches, nothing else. */
    void modelDrafts(String pickupDate, String pickup, String ret) throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("pickupDate", pickupDate);
        criteria.put("pickupBranchName", pickup);
        criteria.put("returnBranchName", ret);
        criteria.put("unresolvedFields", List.of());
        content.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
    }

    ChatService.Answer ask(String message, ChatVehicleSearch.Session session) {
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    @Test
    void theV6CaseABarePlaceTheModelLeftEmptyIsThePickupBranch() throws Exception {
        for (String m : List.of("thuê xe ở đà nẵng ngày 22/12/2026 nhé", "thuê xe ở Đà Nẵng ngày 22/12/2026 nhé",
                                "Mình muốn thuê xe tại chi nhánh KDrive Đà Nẵng ngày 22/12/2026")) {
            modelDrafts("2026-12-22", null, null);
            var a = ask(m, null);
            assertEquals("ASK_MISSING", a.intent(), m);
            assertEquals("dn", a.criteria().pickupBranchId(), m);
            assertEquals("dn", a.criteria().returnBranchId(), "TS7: same-branch default: " + m);
            assertEquals("returnDate", a.criteria().askedField(), m);
        }
        modelDrafts(null, null, null);
        var a = ask("thue xe o ha noi", null);
        assertEquals("hn", a.criteria().pickupBranchId());
        assertEquals("pickupDate", a.criteria().askedField());
        // RT-CHAT-DAY-FREE: only the read-only day check may run before the trip is known; no full search.
        verify(recommendations, atLeast(0)).chatAvailable(any(), any());
        verifyNoMoreInteractions(recommendations);
    }

    @Test
    void aPickupWordWithABarePlaceIsThePickupBranchToo() throws Exception {
        modelDrafts("2026-12-22", null, null);
        var a = ask("thuê xe nhận ở đà nẵng ngày 22/12/2026 nhé", null);
        assertEquals("dn", a.criteria().pickupBranchId());
        assertEquals(a.criteria().pickupBranchId(), a.criteria().returnBranchId(), "TS7: return defaults to pickup");
    }

    @Test
    void theModelsBranchesStandAsTheyWere() throws Exception {
        modelDrafts("2026-12-22", "KDrive Đà Nẵng", "KDrive Đà Nẵng");
        var both = ask("thuê xe ở đà nẵng từ 22/12/2026 nhé", null);
        assertEquals(List.of("dn", "dn"), java.util.Arrays.asList(both.criteria().pickupBranchId(), both.criteria().returnBranchId()));
        modelDrafts("2026-12-22", null, "KDrive Đà Nẵng");
        var returnOnly = ask("thuê xe ở đà nẵng ngày 22/12/2026 nhé", null);
        assertNull(returnOnly.criteria().pickupBranchId(), "a model that placed the return end is not overruled");
        assertEquals("dn", returnOnly.criteria().returnBranchId());
    }

    @Test
    void noBranchIsTakenWhenTheTextSpeaksOfTheReturnNegatesOrHesitates() throws Exception {
        for (String m : List.of(
                                "không thuê ở đà nẵng, ngày 22/12/2026", "thuê xe ở đà nẵng hoặc hà nội ngày 22/12/2026",
                                "thuê xe ở đà nẵng hay ở đâu cũng được, ngày 22/12/2026", "đổi ý, thuê xe ở đà nẵng ngày 22/12/2026",
                                "thuê xe ngày 22/12/2026 đi đà nẵng", "nhận ở Hà Nội rồi chạy ra ở Đà Nẵng ngày 22/12/2026")) {
            modelDrafts("2026-12-22", null, null);
            var a = ask(m, null);
            assertNull(a.criteria().pickupBranchId(), m);
            assertNull(a.criteria().returnBranchId(), m);
        }
    }

    @Test
    void theRuleItselfRefusesTheReturnEndNegationAlternativesAndSeveralBranches() {
        var resolver = new com.carrental.modules.ai.parser.CriteriaResolver(null);
        assertEquals("dn", resolver.barePlace("thuê xe ở đà nẵng ngày 22/12/2026 nhé", active));
        assertEquals("hn", resolver.barePlace("tại chi nhánh KDrive Hà Nội", active));
        for (String m : List.of("trả xe ở đà nẵng ngày 22/12/2026", "thuê xe ngày 22/12/2026, kết thúc ở Đà Nẵng",
                                "không thuê ở đà nẵng", "thuê xe ở đà nẵng hoặc hà nội", "ở đà nẵng hay ở đâu cũng được",
                                "đổi ý, thuê xe ở đà nẵng", "thay vì ở đà nẵng", "thuê xe đi đà nẵng", "ở đà nẵngxyz",
                                "nhận ở Hà Nội rồi chạy ra ở Đà Nẵng", "mình muốn thuê xe"))
            assertNull(resolver.barePlace(m, active), m);
    }

    @Test
    void aSearchThatAlreadyHasABranchIsNotChanged() throws Exception {
        var session = new ChatVehicleSearch.Session("2026-12-22", null, "hn", null, null, null, null, "returnDate");
        modelDrafts(null, null, null);
        var a = ask("à ở đà nẵng nhé", session);
        assertEquals("hn", a.criteria().pickupBranchId(), "an earlier pickup stays; a bare place never moves it");
        assertEquals(a.criteria().pickupBranchId(), a.criteria().returnBranchId(), "TS7: return defaults to pickup");
    }

    @Test
    void aReturnDayAnswerAlsoGivesTheReturnBranchItNames() throws Exception {
        // N5 (H-060): the return day is asked; "Trả ngày … ở chi nhánh Đà Nẵng" gives the return branch too, without the model.
        var session = new ChatVehicleSearch.Session("2027-05-12", null, "dn", null, 1, null, null, "returnDate");
        var a = ask("Trả ngày 14/05/2027 ở chi nhánh Đà Nẵng, xe số tự động nhé.", session);
        assertTrue(a.guards().contains(ChatService.Guard.ANSWERED_WITHOUT_MODEL), a.guards().toString());
        assertEquals("2027-05-14", a.criteria().returnDate());
        assertEquals("dn", a.criteria().returnBranchId());
        assertEquals("dn", a.criteria().pickupBranchId());
        // A branch said for the pickup end does not become the return branch.
        var b = ask("trả ngày 14/05/2027, nhận ở Hà Nội", new ChatVehicleSearch.Session("2027-05-12", null, null, null, 1, null, null, "returnDate"));
        assertEquals("hn", b.criteria().returnBranchId(), "TS7: return defaults to the stated pickup");
        assertEquals("hn", b.criteria().pickupBranchId(), "\"nhận ở Hà Nội\" is read as the pickup by the stated criteria");
    }
}
