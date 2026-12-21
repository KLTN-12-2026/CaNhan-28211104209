package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.recommendation.RecommendationModels;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * C-CHAT-TRIP-ENDS (website 15/12/2026): "tôi sẽ nhận xe ở đà nẵng và trả xe ở hội an", then "nhận 20/12, trả 25/12". The
 * model gave no branch, so both ends were lost and the cheapest car of any branch (TP.HCM) was offered; the reply also
 * spoke of a one-day rental although the return day was known.
 */
class ChatTripEndsTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T03:00:00Z"), ZoneOffset.UTC);
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("ha", "KDrive Hội An"),
        new RentalBranchCatalog.Item("hcm", "KDrive TP.HCM"), new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"));
    ScriptedChatModel model;
    AiDailyQuota quota;
    final java.util.concurrent.atomic.AtomicReference<String> drafted = new java.util.concurrent.atomic.AtomicReference<>();
    RecommendationService recommendations;
    ChatService service;

    @BeforeEach
    void start() throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("unresolvedFields", List.of());
        // As on the website: the model wants a search but names no branch.
        drafted.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
        model = new ScriptedChatModel(call -> new ScriptedChatModel.Response(200, drafted.get()));
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        recommendations = mock(RecommendationService.class);
        ChatSearchTestFacts.available(recommendations);
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(ChatModel.class),
            quota = new AiDailyQuota(100, "10008888", true, Clock.systemUTC()), new ChatVehicleSearch(catalog, recommendations, CLOCK),
            new ChatTimings());
    }

    ChatService.Answer ask(String message, ChatVehicleSearch.Session session) {
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    static RecommendationModels.Item car(String id, long total) {
        return new RecommendationModels.Item(id, "Xe " + id, 5, "AUTO", 5, total, 0, total, 0, List.of());
    }

    @Test
    void bothEndsSaidWithAWordOfIntentAreKeptAndTheDaysThenSearchTheWholeTrip() {
        var first = ask("tôi đang có kế hoạch thuê xe để đi du lịch , tôi sẽ nhận xe ở đà nẵng và trả xe ở hội an", null);
        assertEquals("ASK_MISSING", first.intent());
        assertEquals("dn", first.criteria().pickupBranchId());
        assertEquals("ha", first.criteria().returnBranchId());
        assertEquals(List.of("pickupDate", "returnDate"), first.missing());
        assertFalse(first.reply().contains("chi nhánh nhận xe"), "the branch is not asked again: " + first.reply());
        assertEquals("pickupDate", first.criteria().askedField());
        assertEquals(1, model.asks.size(), "one model call for the first message");
        int calls = model.asks.size();
        int used = quota.status(renter).used();

        var second = ask("tôi muốn nhận xe ngày 20/12 và trả xe ngày 25/12", first.criteria());
        assertEquals(calls, model.asks.size(), "the plain answer needs no model call");
        assertEquals(used, quota.status(renter).used(), "and uses no question of the day");
        assertEquals("SEARCH_VEHICLES", second.intent(), second.reply());
        assertEquals(List.of(), second.missing());
        var sent = ArgumentCaptor.forClass(RecommendationModels.Request.class);
        verify(recommendations).recommendChat(any(), sent.capture(), anyBoolean());
        var c = sent.getValue().criteria();
        assertEquals(LocalDate.parse("2026-12-20"), c.pickupDate());
        assertEquals(LocalDate.parse("2026-12-25"), c.returnDate());
        assertEquals("dn", c.pickupBranchId());
        assertEquals("ha", c.returnBranchId());
    }

    @Test
    void withTheReturnDayKnownButNoBranchTheFreeCountCoversTheWholeTripAndNoCarCardIsShown() {
        var requests = new ArrayList<RecommendationModels.Request>();
        when(recommendations.chatAvailable(any(), any())).thenAnswer(call -> {
            RecommendationModels.Request r = call.getArgument(1);
            requests.add(r);
            // "busy" is free on the first day only; "free" is free for the whole trip.
            var oneDay = r.criteria().returnDate().equals(r.criteria().pickupDate().plusDays(1));
            return "hcm".equals(r.criteria().pickupBranchId())
                ? (oneDay ? List.of(car("cheap", 100_000), car("busy", 90_000)) : List.of(car("cheap", 500_000))) : List.of();
        });
        var asked = new ChatVehicleSearch.Session(null, null, null, null, null, null, null, "pickupDate");
        var a = ask("tôi muốn nhận xe ngày 20/12 và trả xe ngày 25/12", asked);
        assertEquals("ASK_MISSING", a.intent());
        assertEquals("2026-12-25", a.criteria().returnDate(), "the return day is kept");
        assertNull(a.criteria().pickupBranchId(), "the same-branch assumption is never put in the session");
        assertNull(a.criteria().returnBranchId());
        assertEquals("2026-12-20", a.criteria().pickupDate());
        assertFalse(requests.isEmpty());
        for (var r : requests) {
            assertEquals(LocalDate.parse("2026-12-20"), r.criteria().pickupDate());
            assertEquals(LocalDate.parse("2026-12-25"), r.criteria().returnDate(), "the whole trip is checked");
            assertEquals(r.criteria().pickupBranchId(), r.criteria().returnBranchId(), "counted as a same-branch trip");
        }
        assertTrue(a.reply().startsWith("Từ 20/12/2026 đến 25/12/2026 (5 ngày) còn 1 xe trống cả chuyến"), a.reply());
        assertTrue(a.reply().contains("nếu nhận và trả cùng một chi nhánh"), a.reply());
        assertFalse(a.reply().contains("tính thuê 1 ngày"), a.reply());
        assertEquals(List.of(), a.cards(), "no card leads to a car at a branch the customer did not choose");
    }

    @Test
    void withOnlyThePickupDayAndNoBranchTheCountsStayButNoCardIsShown() {
        when(recommendations.chatAvailable(any(), any())).thenReturn(List.of(car("x", 100_000)));
        var asked = new ChatVehicleSearch.Session(null, null, null, null, null, null, null, "pickupDate");
        var a = ask("tôi muốn nhận xe ngày 20/12", asked);
        assertTrue(a.reply().startsWith("Ngày 20/12/2026 còn 3 xe trống"), a.reply());
        assertTrue(a.reply().contains("tính thuê 1 ngày"), a.reply());
        assertEquals(List.of(), a.cards());
    }

    @Test
    void anEndTheModelGaveIsNotOverwrittenByTheText() throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("pickupBranchName", "KDrive Đà Nẵng");
        criteria.put("unresolvedFields", List.of());
        drafted.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
        var a = ask("tôi sẽ nhận xe ở đà nẵng và trả xe ở hội an", null);
        assertEquals("dn", a.criteria().pickupBranchId(), "the model's pickup stays");
        assertEquals("ha", a.criteria().returnBranchId(), "the end the model left empty comes from the text");
    }

    @Test
    void aKnownPickupBranchStillGetsTheOneDayCards() {
        when(recommendations.chatAvailable(any(), any())).thenReturn(List.of(car("x", 100_000)));
        var asked = new ChatVehicleSearch.Session(null, null, "dn", "dn", null, null, null, "pickupDate");
        var a = ask("tôi muốn nhận xe ngày 20/12", asked);
        assertTrue(a.reply().startsWith("Ngày 20/12/2026 còn 1 xe trống"), a.reply());
        assertEquals(1, a.cards().size(), "cards stay once the customer chose the branch");
        assertEquals(List.of("DAY_AVAILABLE"), a.cards().get(0).reasonCodes());
    }
}
