package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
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
 * DEMO-W5 (07/12/2026): "có 3 triệu, thuê xe 4 chỗ, nhận ở Đà Nẵng" without dates prices only the cars now at the
 * pickup branch, and the reply names that branch; with no branch known the whole catalog is still priced.
 */
class ChatCatalogBranchTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T03:00:00Z"), ZoneOffset.UTC);
    static final String ASKED = "hiện tại tôi có khoảng 3 triệu và muốn thuê xe 4 chỗ , nhận xe ở đà nẵng có xe nào hiện tại đang rảnh không";
    final AtomicReference<String> content = new AtomicReference<>();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"),
        new RentalBranchCatalog.Item("hcm", "KDrive TP.HCM"));
    RecommendationService recommendations;
    ChatService service;

    @BeforeEach
    void start() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", new ScriptedChatModel(call -> new ScriptedChatModel.Response(200, content.get())));
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        recommendations = mock(RecommendationService.class);
        when(recommendations.chatCatalog(any(), anyLong(), anyBoolean(), any(), any())).thenAnswer(call -> {
            String branch = call.getArgument(4);
            var dn = new RecommendationService.CatalogPrice("dn-everest", "Ford Everest", 7, "AUTO", 1_400_000, 2);
            var hcm = new RecommendationService.CatalogPrice("hcm-territory", "Ford Territory", 5, "AUTO", 1_300_000, 2);
            return branch == null ? List.of(dn, hcm) : "dn".equals(branch) ? List.of(dn) : List.of();
        });
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(ChatModel.class),
            new AiDailyQuota(100, "10008888", true, Clock.systemUTC()), new ChatVehicleSearch(catalog, recommendations, CLOCK),
            new ChatTimings());
    }

    void modelDrafts(String pickup) throws Exception {
        var criteria = new LinkedHashMap<String, Object>();
        for (String k : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "passengers", "budgetVndTotal", "transmission"))
            criteria.put(k, null);
        criteria.put("pickupBranchName", pickup);
        criteria.put("passengers", 4);
        criteria.put("budgetVndTotal", 3_000_000);
        criteria.put("unresolvedFields", List.of());
        content.set(JSON.writeValueAsString(Map.of("intent", "SEARCH_VEHICLES", "reply", "ok", "criteria", criteria)));
    }

    ChatService.Answer ask(String message) {
        return service.answer(renter, message, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    @Test
    void theOwnersQuestionGivesOnlyCarsAtTheDaNangBranch() throws Exception {
        for (String pickup : java.util.Arrays.asList("KDrive Đà Nẵng", null)) {
            clearInvocations(recommendations);
            modelDrafts(pickup);
            var a = ask(ASKED);
            assertEquals("dn", a.criteria().pickupBranchId(), "drafted as " + pickup);
            verify(recommendations).chatCatalog(any(), eq(3_000_000L), eq(false), eq(4), eq("dn"));
            assertEquals(List.of("dn-everest"), a.cards().stream().map(ChatVehicleSearch.Card::vehicleId).toList());
            assertTrue(a.reply().contains("Giá tham khảo của các mẫu xe đang hoạt động đang ở KDrive Đà Nẵng;"), a.reply());
            assertTrue(a.reply().contains("Chưa kiểm tra lịch trống"), a.reply());
        }
    }

    @Test
    void aBranchWithNoCarInBudgetSaysSoWithItsName() throws Exception {
        modelDrafts("KDrive TP.HCM");
        var a = ask("có 3 triệu, thuê xe 4 chỗ nhận ở TP.HCM");
        assertEquals("hcm", a.criteria().pickupBranchId());
        assertEquals(List.of(), a.cards());
        assertTrue(a.reply().startsWith("Chưa có mẫu xe đang hoạt động đang ở KDrive TP.HCM đủ chỗ"), a.reply());
    }

    @Test
    void withoutABranchTheWholeCatalogIsStillPriced() throws Exception {
        modelDrafts(null);
        var a = ask("có 3 triệu, thuê xe 4 chỗ");
        assertNull(a.criteria().pickupBranchId());
        verify(recommendations).chatCatalog(any(), eq(3_000_000L), eq(false), eq(4), isNull());
        assertEquals(2, a.cards().size());
        assertTrue(a.reply().contains("Giá tham khảo của các mẫu xe đang hoạt động;"), a.reply());
    }
    @Test
    void aClosingQuestionWordDoesNotHideTheBarePlace() {
        var resolver = new com.carrental.modules.ai.parser.CriteriaResolver(null);
        for (String m : List.of(ASKED, "nhận xe ở đà nẵng có xe nào đang rảnh không", "thuê xe ở đà nẵng được không ạ",
                                "có xe ở Đà Nẵng không nhỉ"))
            assertEquals("dn", resolver.barePlace(m, active), m);
        for (String m : List.of("không thuê ở đà nẵng", "thuê xe ở đà nẵng thì không", "ở đà nẵng là không",
                                "không nhận ở đà nẵng có được không", "thuê ở đà nẵng hay TP.HCM được không",
                                "trả xe ở đà nẵng được không"))
            assertNull(resolver.barePlace(m, active), m);
    }
}
