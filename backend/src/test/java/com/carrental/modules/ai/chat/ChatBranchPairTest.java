package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * CHAT-BRANCH-PAIR (website 17/12/2026): "ngày nhận là 20/12 ngày trả là 22/12 nhận ở đà nẵng và trả ở huế" named both
 * ends in one clause, the model left both branches empty and the chat asked for the pickup branch again. Two branches,
 * each written right after its own end ("nhận/lấy … ở X", "trả … ở Y"), now bind those ends whatever the model drafts;
 * an alternative, a negation or a branch without its own end is still left to the model.
 */
class ChatBranchPairTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T03:00:00Z"), ZoneOffset.UTC);
    final AtomicReference<String> content = new AtomicReference<>();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"),
        new RentalBranchCatalog.Item("hue", "KDrive Huế"), new RentalBranchCatalog.Item("hn", "KDrive Hà Nội"),
        new RentalBranchCatalog.Item("ha", "KDrive Hội An"));
    ChatService service;

    @BeforeEach
    void start() {
        var model = new ScriptedChatModel(call -> new ScriptedChatModel.Response(200, content.get()));
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        var recommendations = mock(RecommendationService.class);
        ChatSearchTestFacts.available(recommendations);
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(ChatModel.class),
            new AiDailyQuota(100, "10008888", true, Clock.systemUTC()), new ChatVehicleSearch(catalog, recommendations, CLOCK),
            new ChatTimings());
    }

    /** The model's search draft: these days and branches, nothing else decided. */
    void modelDrafts(String pickupDate, String returnDate, String pickup, String ret) throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("pickupDate", pickupDate);
        criteria.put("returnDate", returnDate);
        criteria.put("pickupBranchName", pickup);
        criteria.put("returnBranchName", ret);
        criteria.put("unresolvedFields", List.of());
        content.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
    }

    ChatService.Answer ask(String message, ChatVehicleSearch.Session session) {
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    /** The website conversation: a first ask, then both days and both ends in one clause; the model drafts no branch. */
    @Test void theWebsiteCaseBindsBothEndsAfterTheFirstQuestion() throws Exception {
        modelDrafts(null, null, null, null);
        var first = ask("tôi muốn thuê xe ô tô màu đỏ 4 chỗ", null);
        assertEquals("ASK_MISSING", first.intent());
        modelDrafts("2026-12-20", "2026-12-22", null, null);
        var a = ask("ngày nhận là 20/12 ngày trả là 22/12 nhận ở đà nẵng và trả ở huế", first.criteria());
        assertEquals("dn", a.criteria().pickupBranchId());
        assertEquals("hue", a.criteria().returnBranchId());
        assertEquals("2026-12-20", a.criteria().pickupDate());
        assertEquals("2026-12-22", a.criteria().returnDate());
        assertNotEquals("pickupBranchId", a.criteria().askedField(), "the pickup branch is not asked again");
    }

    @Test void theTextWinsOverAModelThatSwapsOrDropsTheEnds() throws Exception {
        for (String m : List.of(
                "nhận ở Đà Nẵng và trả ở Huế ngày 20/12/2026 đến 22/12/2026",
                "trả xe ở Huế và nhận xe ở Đà Nẵng, từ 20/12/2026 đến 22/12/2026",
                "lấy xe tại chi nhánh KDrive Đà Nẵng ngày 20/12/2026 trả tại KDrive Huế ngày 22/12/2026",
                "nhan o da nang tra o hue tu 20/12/2026 den 22/12/2026")) {
            for (String[] drafted : List.of(new String[]{null, null}, new String[]{"KDrive Huế", "KDrive Đà Nẵng"})) {
                modelDrafts("2026-12-20", "2026-12-22", drafted[0], drafted[1]);
                var a = ask(m, null);
                assertEquals("dn", a.criteria().pickupBranchId(), m + " / model " + drafted[0]);
                assertEquals("hue", a.criteria().returnBranchId(), m + " / model " + drafted[0]);
            }
        }
    }

    /** No pair is read from these: the model's draft (here: no branch) stands, so the pickup branch is still asked. */
    @Test void alternativesNegationsAndBranchesWithoutTheirOwnEndAreNotBound() throws Exception {
        for (String m : List.of(
                "nhận ở Đà Nẵng hoặc Huế, trả ở Hội An từ 20/12/2026 đến 22/12/2026",
                "không nhận ở Đà Nẵng mà trả ở Huế từ 20/12/2026 đến 22/12/2026",
                "nhận ở Đà Nẵng và Huế từ 20/12/2026 đến 22/12/2026",
                "nhận ở Đà Nẵng rồi nhận ở Huế từ 20/12/2026 đến 22/12/2026",
                "đi từ Đà Nẵng ra Huế từ 20/12/2026 đến 22/12/2026")) {
            modelDrafts("2026-12-20", "2026-12-22", null, null);
            var a = ask(m, null);
            assertFalse("dn".equals(a.criteria().pickupBranchId()) && "hue".equals(a.criteria().returnBranchId()), m);
        }
    }
}
