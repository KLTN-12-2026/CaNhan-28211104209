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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * A2.2 (13/12/2026): branch questions are answered by the backend from the ACTIVE branches, with the approved rule
 * K-D01, without the model and without the allowance. The v9 messages (R-89, R-90, K-36) are checked with new
 * wordings beside them; searches that name a branch must still reach the search or the model.
 */
class ChatBranchQuestionsTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T03:00:00Z"), ZoneOffset.UTC);
    static final RentalBranchCatalog.Item DN = new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng");
    static final RentalBranchCatalog.Item HN = new RentalBranchCatalog.Item("hn", "KDrive Hà Nội");
    final AtomicInteger calls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> branches = new ArrayList<>(List.of(DN, HN));
    AiDailyQuota quota;
    ChatService service;

    @BeforeEach
    void start() throws Exception { build(100); }

    void build(int allowance) throws Exception {
        String answer = JSON.writeValueAsString(Map.of("intent", "ANSWER", "reply", "CHUA_CO", "citations", List.of()));
        var model = new ScriptedChatModel(call -> { calls.incrementAndGet(); return new ScriptedChatModel.Response(200, answer); });
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenAnswer(i -> List.copyOf(branches));
        quota = new AiDailyQuota(allowance, "10008888", true, Clock.systemUTC());
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(ChatModel.class),
            quota, new ChatVehicleSearch(catalog, mock(RecommendationService.class), CLOCK), new ChatTimings());
    }

    ChatService.Answer ask(String message) { return ask(message, null); }

    ChatService.Answer ask(String message, ChatVehicleSearch.Session session) {
        calls.set(0);
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    String rule() { return KB.find("K-D01").orElseThrow().answer(); }

    ChatService.Answer branchAnswer(String message) {
        var a = ask(message);
        assertEquals("ANSWER", a.intent(), message);
        assertTrue(a.guards().contains(ChatService.Guard.BRANCH_QUESTION), message + " " + a.guards());
        assertEquals(List.of("K-D01"), a.citations(), message);
        assertTrue(a.reply().contains(rule()), message);
        assertTrue(a.reply().contains("Các chi nhánh KDrive đang hoạt động: KDrive Đà Nẵng, KDrive Hà Nội."), a.reply());
        assertEquals(0, calls.get(), "no model call: " + message);
        return a;
    }

    @Test
    void aPlaceWithoutABranchIsNamedAndTheActiveBranchesListed() {
        for (String m : List.of("sg có chi nhánh ko", "Sài Gòn có chi nhánh không vậy?", "bên mình có chi nhánh ở TP.HCM không",
                "Hồ Chí Minh có chi nhánh KDrive chưa ạ"))
            assertTrue(branchAnswer(m).reply().startsWith("Hiện KDrive chưa có chi nhánh ở TP. Hồ Chí Minh."), m);
        for (String m : List.of("Hội An nhận xe đc ko", "hoi an nhan xe duoc khong", "thuê xe ở Hội An được không ạ",
                "trả xe tại Hội An được không"))
            assertTrue(branchAnswer(m).reply().startsWith("Hiện KDrive chưa có chi nhánh ở Hội An."), m);
        assertTrue(branchAnswer("Huế có chi nhánh không").reply().startsWith("Hiện KDrive chưa có chi nhánh ở Huế."));
    }

    @Test
    void aPlaceWithABranchIsConfirmed() {
        for (String m : List.of("Đà Nẵng có chi nhánh không", "ĐN có chi nhánh ko", "có chi nhánh ở da nang khong"))
            assertTrue(branchAnswer(m).reply().startsWith("Có, chi nhánh KDrive Đà Nẵng đang hoạt động."), m);
    }

    @Test
    void aListQuestionListsTheActiveBranches() {
        for (String m : List.of("vậy hiện tại KDrive có những chi nhánh nào đang hoạt động thế?", "KDrive có mấy chi nhánh",
                "chi nhánh ở đâu vậy", "cho mình xin danh sách chi nhánh", "bên bạn có chi nhánh không"))
            assertTrue(branchAnswer(m).reply().startsWith("Các chi nhánh KDrive đang hoạt động:"), m);
        // Two places at once: the list, not a claim about one of them.
        assertTrue(branchAnswer("Hội An hay Huế có chi nhánh không").reply().startsWith("Các chi nhánh KDrive đang hoạt động:"));
    }

    /**
     * CHAT-BRANCH-LIST (18/12/2026, website): "hệ thống KDrive có chi nhánh ở những tỉnh nào" got the "no information"
     * reply. Asking in which provinces, cities or areas the branches are is a list question too.
     */
    @Test
    void askingInWhichProvincesOrCitiesListsTheActiveBranches() {
        for (String m : List.of("hiện tại hệ thống Kdrive có chi nhánh ở những tỉnh nào",
                "hệ thống KDrive có chi nhánh ở những tỉnh nào", "KDrive có chi nhánh ở tỉnh nào",
                "chi nhánh KDrive nằm ở các thành phố nào", "bên bạn có chi nhánh tại những tỉnh thành nào vậy",
                "những tỉnh nào có chi nhánh KDrive", "thành phố nào có chi nhánh của KDrive?",
                "kdrive co chi nhanh o nhung khu vuc nao"))
            assertTrue(branchAnswer(m).reply().startsWith("Các chi nhánh KDrive đang hoạt động:"), m);
    }

    /** CHAT-BRANCH-LIST round 2 (website): asking where KDrive itself is, without the word "chi nhánh". */
    @Test
    void askingWhereKDriveIsListsTheActiveBranches() {
        for (String m : List.of("hệ thống Kdrive có ở những tỉnh nào", "những tỉnh có KDrive",
                "KDrive có mặt ở những thành phố nào?", "các tỉnh thành nào có KDrive vậy", "kdrive hoạt động ở đâu",
                "KDrive ở những tỉnh nào"))
            assertTrue(branchAnswer(m).reply().startsWith("Các chi nhánh KDrive đang hoạt động:"), m);
    }

    /** Without KDrive or with a search the same province words are not a branch question. */
    @Test
    void provinceWordsWithoutKDriveOrWithASearchAreNotBranchQuestions() {
        for (String m : List.of("những tỉnh nào đẹp nhất miền Trung", "KDrive có ở những tỉnh nào có xe 7 chỗ",
                "những tỉnh có KDrive còn xe trống ngày 20/01/2027", "KDrive là gì")) {
            var a = ask(m);
            assertFalse(a.guards().contains(ChatService.Guard.BRANCH_QUESTION), m + " " + a.guards());
        }
    }

    /** The same words with a vehicle, dates or a party size are still a search, and no province makes no list. */
    @Test
    void provinceWordsWithASearchOrWithoutBranchesAreNotBranchQuestions() {
        for (String m : List.of("chi nhánh ở những tỉnh nào có xe 7 chỗ", "tỉnh nào có chi nhánh còn xe trống ngày 20/01/2027",
                "những tỉnh nào thuê xe rẻ nhất", "Đà Nẵng thuộc tỉnh nào")) {
            var a = ask(m);
            assertFalse(a.guards().contains(ChatService.Guard.BRANCH_QUESTION), m + " " + a.guards());
        }
    }

    @Test
    void theAnswerUsesNoAllowance() throws Exception {
        build(1);
        for (int i = 0; i < 3; i++) branchAnswer("sg có chi nhánh ko");
        assertEquals(1, quota.status(renter).remaining(), "the daily allowance of 1 is untouched");
    }

    @Test
    void duringASearchTheCriteriaAreKept() {
        var session = new ChatVehicleSearch.Session(null, null, "dn", null, 4, null, null, null);
        var a = ask("vậy KDrive có những chi nhánh nào?", session);
        assertTrue(a.guards().contains(ChatService.Guard.BRANCH_QUESTION), a.guards().toString());
        assertNotNull(a.criteria(), "the search goes on");
        assertEquals("dn", a.criteria().pickupBranchId());
        assertEquals(0, calls.get());
    }

    @Test
    void anInactiveBranchIsNotListedAndAnEmptyCatalogIsSaid() {
        branches.remove(HN);
        var a = ask("Hà Nội có chi nhánh không");
        assertTrue(a.reply().startsWith("Hiện KDrive chưa có chi nhánh ở Hà Nội. Các chi nhánh KDrive đang hoạt động: KDrive Đà Nẵng."),
            a.reply());
        branches.clear();
        var none = ask("có những chi nhánh nào");
        assertTrue(none.reply().startsWith("Hiện hệ thống chưa có chi nhánh KDrive nào đang hoạt động."), none.reply());
        assertFalse(none.reply().contains(ChatBranchQuestions.NEXT_STEP));
        assertEquals(0, calls.get());
    }

    @Test
    void searchesAndOtherQuestionsAreNotBranchQuestions() {
        for (String m : List.of(
                "nhận ở Đà Nẵng được không ạ",                      // v9 R-77: an ACTIVE branch named → the search
                "tìm xe ở Đà Nẵng ngày 20/01/2027",
                "có xe nào trống ở Hội An vào mùng 3 Tết không",     // asks for vehicles
                "Hội An nhận xe 7 chỗ được không",
                "thuê xe ở Huế cho 4 người được không",
                "Hội An nhận xe ngày 20/01/2027 được không",
                "trả xe trễ được không",                             // no place
                "lấy xe sớm hơn giờ hẹn được không",
                "nhận xe tại sân bay được không",                    // not a place on the list: the model, as before
                "ngân sách 3 triệu thuê ở Huế được không")) {
            var a = ask(m);
            assertFalse(a.guards().contains(ChatService.Guard.BRANCH_QUESTION), m + " " + a.guards());
        }
    }

    @Test
    void theReaderAloneSeparatesTheForms() {
        var active = List.of(DN, HN);
        assertNull(ChatBranchQuestions.read("nhận ở Hà Nội được không", active));
        assertEquals(ChatBranchQuestions.Kind.PLACE, ChatBranchQuestions.read("Nha Trang có chi nhánh không", active).kind());
        assertEquals("Nha Trang", ChatBranchQuestions.read("Nha Trang có chi nhánh không", active).place());
        assertNull(ChatBranchQuestions.read("Nha Trang có chi nhánh", active), "a statement, not a question");
        var seeded = new RentalBranchCatalog.Item("dn", "Đà Nẵng · mẫu");
        assertEquals(seeded, ChatBranchQuestions.read("đà nẵng có chi nhánh không", List.of(seeded, HN)).branch(),
            "a branch name with a suffix still carries the place");
        assertFalse(ChatBranchQuestions.cue("xe có giao tận nơi không"));
    }
}
