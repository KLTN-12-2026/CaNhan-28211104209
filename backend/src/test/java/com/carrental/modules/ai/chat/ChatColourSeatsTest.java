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
 * C-CHAT-COLOUR (lecturer question 15/12/2026): "tôi sẽ nhận xe ở đà nẵng và trả xe ở hội an", then "nhận 20/12, trả 25/12". The
 * model gave no branch, so both ends were lost and the cheapest car of any branch (TP.HCM) was offered; the reply also
 * spoke of a one-day rental although the return day was known.
 */
class ChatColourSeatsTest {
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
    void aRedFourSeaterIsSearchedAsFourPeopleAndTheColourIsSaidToBeUnfiltered() {
        var first = ask("tôi muốn thuê xe 4 chỗ màu đỏ", null);
        assertEquals("ASK_MISSING", first.intent());
        assertEquals(4, first.criteria().passengers(), "a 4-seater means room for 4; the fleet's 5-seaters fit");
        assertTrue(first.reply().endsWith("Mình chưa lọc được theo: màu xe."), first.reply());

        var found = ask("tôi muốn thuê xe 4 chỗ màu đỏ ở đà nẵng ngày 20/12/2026 đến 22/12/2026", null);
        assertEquals("SEARCH_VEHICLES", found.intent(), found.reply());
        assertTrue(found.reply().contains("Mình chưa lọc được theo: màu xe."), found.reply());
        var sent = ArgumentCaptor.forClass(RecommendationModels.Request.class);
        verify(recommendations).recommendChat(any(), sent.capture(), anyBoolean());
        assertEquals(4, sent.getValue().criteria().passengers());
        assertEquals("dn", sent.getValue().criteria().pickupBranchId());
    }

    @Test
    void whenTheModelReadsTheColourAsAnOtherWishTheApprovedNameIsSaid() throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("unresolvedFields", List.of());
        criteria.put("qualityWanted", List.of());
        criteria.put("qualityDeclined", List.of());
        criteria.put("qualityOther", true);
        drafted.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
        var a = ask("tôi muốn thuê xe 4 chỗ màu đỏ", null);
        assertTrue(a.reply().endsWith("Mình chưa lọc được theo: màu xe."), a.reply());
        assertEquals(4, a.criteria().passengers());
    }
}
