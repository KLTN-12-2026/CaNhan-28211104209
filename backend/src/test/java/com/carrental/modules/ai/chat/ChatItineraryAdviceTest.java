package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.chat.ChatItineraryAdvice.Need;
import com.carrental.modules.ai.chat.ChatItineraryAdvice.Source;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.ai.itinerary.service.ItineraryChatPlanner;
import com.carrental.modules.ai.itinerary.service.ItineraryChatPlanner.Kind;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * C-ITIN-CHAT (14/12/2026): the chat suggests a one-day sightseeing plan computed by the backend. Requests are read
 * strictly (start branch by its role in the sentence, one readable day, a same-day window); anything unsure is asked
 * back. The plan is worded from its own figures; no model call, no allowance, nothing saved. Clock: Sunday 13/12/2026
 * 10:00 in Vietnam.
 */
class ChatItineraryAdviceTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T03:00:00Z"), ZoneOffset.UTC);
    static final LocalDate TODAY = LocalDate.parse("2026-12-13");
    static final LocalTime TEN = LocalTime.of(10, 0);
    static final RentalBranchCatalog.Item DN = new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng");
    static final RentalBranchCatalog.Item HUE = new RentalBranchCatalog.Item("hue", "KDrive Huế");
    static final RentalBranchCatalog.Item HA = new RentalBranchCatalog.Item("ha", "KDrive Hội An");
    static final RentalBranchCatalog.Item HN = new RentalBranchCatalog.Item("hn", "KDrive Hà Nội");
    static final List<RentalBranchCatalog.Item> ACTIVE = List.of(DN, HUE, HA, HN);
    static final CriteriaResolver NAMES = new CriteriaResolver(null);

    // ---- Reading ----

    static ChatItineraryAdvice.Request read(String message) { return read(message, null, null, TEN); }

    static ChatItineraryAdvice.Request read(String message, String sessionBranch, String sessionDate, LocalTime now) {
        String dated = CriteriaResolver.withRelativeDates(message, TODAY, null);
        return ChatItineraryAdvice.read(message, dated, ACTIVE, NAMES, sessionBranch, sessionDate, TODAY, now);
    }

    @Test void requestsForASightseeingDayAreRecognised() {
        for (String m : List.of("Gợi ý lịch trình 1 ngày ở Đà Nẵng", "đi chơi Đà Nẵng 1 ngày nên đi đâu",
                "Mai mình thuê xe ở Đà Nẵng, đi chơi 1 ngày nên đi đâu?", "tư vấn hành trình tham quan Đà Nẵng ngày 20/12",
                "lên lịch trình đi chơi cho mình xuất phát từ KDrive Huế", "goi y lich trinh di choi hoi an",
                "đi chơi gì trong 1 ngày ở Huế", "lập giúp mình lịch tham quan buổi chiều"))
            assertTrue(ChatItineraryAdvice.cue(m), m);
    }

    @Test void howToRentalFuelAndPolicyQuestionsAreNotItineraryRequests() {
        for (String m : List.of("Cách lưu hành trình đã lập?", "làm sao để xóa lịch trình đã lưu", "xem lại hành trình đã lưu ở đâu",
                "tìm xe 7 chỗ ở Đà Nẵng ngày 20/12", "đặt xe số tự động đi chơi Đà Nẵng nên đi đâu", "trạm xăng nên đi đâu",
                "Đơn chờ xác nhận được giữ bao lâu?", "hướng dẫn lập hành trình", "lịch trình là gì", "Đà Nẵng có chi nhánh không"))
            assertFalse(ChatItineraryAdvice.cue(m), m);
    }

    @Test void theStartBranchIsTakenFromItsRoleInTheSentence() {
        assertEquals("dn", read("Gợi ý lịch trình 1 ngày ở Đà Nẵng").branchId());
        assertEquals("dn", read("đi chơi Đà Nẵng 1 ngày nên đi đâu").branchId());
        assertEquals("hue", read("Gợi ý lịch trình xuất phát từ KDrive Huế rồi ghé Đà Nẵng").branchId());
        assertEquals("dn", read("Gợi ý lịch trình bắt đầu ở Đà Nẵng").branchId());
        assertEquals("ha", read("gợi ý lịch trình từ 8h đến 17h ở Hội An").branchId(), "\"từ 8h\" is a time, not a start place");
        assertEquals("ha", read("tư vấn lịch trình Hội An").branchId(), "\"tư vấn\" is not \"từ\"");
        assertEquals("dn", read("gợi ý lịch trình lúc 9h đến 17h ở Đà Nẵng").branchId(), "\"đến 17h\" is a time, not a visit");
        assertEquals(Need.ASK_BRANCH, read("gợi ý lịch trình từ 8h đến 17h rồi ghé Đà Nẵng").need(), "a visit after the times is still a visit");
        var r = read("Gợi ý lịch trình 1 ngày ở Đà Nẵng");
        assertEquals(Source.TEXT, r.branchSource());
        assertEquals("KDrive Đà Nẵng", r.branchName());
    }

    @Test void anUnclearStartIsAskedBackAndNeverGuessed() {
        for (String m : List.of("Gợi ý lịch trình xuất phát từ Quy Nhơn, ghé KDrive Đà Nẵng", "Gợi ý lịch trình bắt đầu ở Quy Nhơn",
                "gợi ý lịch trình ghé Đà Nẵng chơi", "Gợi ý lịch trình 1 ngày ở Đà Nẵng và Huế", "gợi ý lịch trình không đi Huế",
                "gợi ý lịch trình ở Quy Nhơn", "nên đi đâu chơi"))
            assertEquals(Need.ASK_BRANCH, read(m).need(), m);
        for (String m : List.of("Gợi ý lịch trình xuất phát từ không phải KDrive Huế", "Gợi ý lịch trình bắt đầu ở ngoài Đà Nẵng"))
            assertEquals(Need.ASK_BRANCH, read(m).need(), "a negated start is never taken: " + m);
        // A start place said but not recognised is asked even when the vehicle search has a pickup branch.
        assertEquals(Need.ASK_BRANCH, read("Gợi ý lịch trình bắt đầu ở Quy Nhơn", "dn", null, TEN).need());
    }

    @Test void withoutAPlaceTheSearchPickupBranchIsUsedOnlyWhileActive() {
        var r = read("nên đi đâu chơi", "hue", null, TEN);
        assertEquals(Need.PLAN, r.need());
        assertEquals("hue", r.branchId());
        assertEquals(Source.SESSION, r.branchSource());
        assertEquals(Need.ASK_BRANCH, read("nên đi đâu chơi", "closed-branch", null, TEN).need());
    }

    @Test void theDayIsOneReadableDateTheSearchPickupDayOrTomorrow() {
        var written = read("Gợi ý lịch trình ở Đà Nẵng ngày 20/12/2026");
        assertEquals(LocalDate.parse("2026-12-20"), written.date());
        assertEquals(Source.TEXT, written.dateSource());
        assertEquals(LocalDate.parse("2026-12-14"), read("Gợi ý lịch trình ngày mai ở Đà Nẵng").date());
        for (String m : List.of("Gợi ý lịch trình ở Đà Nẵng 20.12.2026", "Gợi ý lịch trình ở Đà Nẵng 20-12-2026",
                "Gợi ý lịch trình ở Đà Nẵng 2026-12-20", "Gợi ý lịch trình ở Đà Nẵng ngày 20 tháng 12 năm 2026")) {
            var r = read(m, null, "2026-12-22", TEN);
            assertEquals(LocalDate.parse("2026-12-20"), r.date(), m);
            assertEquals(Source.TEXT, r.dateSource(), m);
        }
        var none = read("Gợi ý lịch trình ở Đà Nẵng");
        assertEquals(LocalDate.parse("2026-12-14"), none.date());
        assertEquals(Source.DEFAULT, none.dateSource());
        var session = read("Gợi ý lịch trình ở Đà Nẵng", null, "2026-12-22", TEN);
        assertEquals(LocalDate.parse("2026-12-22"), session.date());
        assertEquals(Source.SESSION, session.dateSource());
    }

    @Test void aDaySaidButNotReadForSureIsAskedNotReplaced() {
        for (String m : List.of("Gợi ý lịch trình ở Đà Nẵng ngày 31/02/2027", "Gợi ý lịch trình ở Đà Nẵng ngày 20/12/2026 hoặc 21/12/2026",
                "Gợi ý lịch trình ở Đà Nẵng 31.02.2027", "Gợi ý lịch trình ở Đà Nẵng 20.12",
                "Gợi ý lịch trình ở Đà Nẵng ngày 45"))
            assertEquals(Need.ASK_DATE, read(m, null, "2026-12-22", TEN).need(), m);
        assertEquals(Need.DATE_OUT_OF_RANGE, read("Gợi ý lịch trình ở Đà Nẵng ngày 10/12/2026").need());
        assertEquals(Need.DATE_OUT_OF_RANGE, read("Gợi ý lịch trình ở Đà Nẵng ngày 14/03/2027").need(), "today + 91");
        assertEquals(Need.PLAN, read("Gợi ý lịch trình ở Đà Nẵng ngày 13/03/2027").need(), "today + 90");
    }

    @Test void theWindowIsSaidHoursAPartOfDayOrEightToFive() {
        assertWindow("Gợi ý lịch trình ở Đà Nẵng ngày mai từ 9h đến 16h30", "09:00", "16:30");
        assertWindow("Gợi ý lịch trình ở Đà Nẵng ngày mai 7:30-12:00", "07:30", "12:00");
        assertWindow("Gợi ý lịch trình ở Đà Nẵng ngày mai bắt đầu lúc 9h", "09:00", "17:00");
        assertWindow("Gợi ý lịch trình buổi chiều ngày mai ở Đà Nẵng", "13:00", "18:00");
        assertWindow("Gợi ý lịch trình buổi sáng ngày mai ở Đà Nẵng", "08:00", "12:00");
        assertWindow("Gợi ý lịch trình ngày mai ở Đà Nẵng", "08:00", "17:00");
        for (String m : List.of("Gợi ý lịch trình ngày mai ở Đà Nẵng từ 17h đến 9h", "Gợi ý lịch trình ngày mai ở Đà Nẵng từ 23h đến 1h",
                "Gợi ý lịch trình ngày mai ở Đà Nẵng từ 16h", "Gợi ý lịch trình ngày mai ở Đà Nẵng khoảng 9h",
                "Gợi ý lịch trình ngày mai ở Đà Nẵng từ 25h đến 26h"))
            assertEquals(Need.ASK_TIME, read(m).need(), m);
    }

    static void assertWindow(String message, String start, String end) {
        var r = read(message);
        assertEquals(Need.PLAN, r.need(), message);
        assertEquals(LocalTime.parse(start), r.start(), message);
        assertEquals(LocalTime.parse(end), r.end(), message);
    }

    @Test void todayStartsSoonestFifteenMinutesAheadAndNeverCrossesMidnight() {
        var r = read("Gợi ý lịch trình hôm nay ở Đà Nẵng");
        assertEquals(TODAY, r.date());
        assertEquals(LocalTime.of(10, 15), r.start(), "10:00 + 15 min");
        assertEquals(LocalTime.of(17, 0), r.end());
        assertEquals(LocalTime.of(10, 30), read("Gợi ý lịch trình hôm nay ở Đà Nẵng", null, null, LocalTime.of(10, 7)).start());
        var afternoon = read("Gợi ý lịch trình buổi chiều hôm nay ở Đà Nẵng");
        assertEquals(LocalTime.of(13, 0), afternoon.start(), "a later part of the day keeps its own start");
        assertEquals(Need.TOO_LATE_TODAY, read("Gợi ý lịch trình buổi sáng hôm nay ở Đà Nẵng", null, null, LocalTime.of(11, 0)).need());
        assertEquals(Need.TOO_LATE_TODAY, read("Gợi ý lịch trình hôm nay ở Đà Nẵng", null, null, LocalTime.of(16, 0)).need());
        assertEquals(Need.TOO_LATE_TODAY, read("Gợi ý lịch trình hôm nay ở Đà Nẵng từ 8h đến 23h30", null, null, LocalTime.of(23, 50)).need(),
            "23:50 + 15 rounds past midnight");
    }

    // ---- Wording ----

    static ItineraryPreviewResponse.ScheduleItem item(int order, String name, String arrival, String departure, Integer wait, Integer next) {
        return new ItineraryPreviewResponse.ScheduleItem(order, "id" + order, name, "Bảo tàng", 16.0, 108.2, arrival, departure, 60, wait,
            next, next == null ? null : 2000.0, "INTERVALS", null, null, null, null, null, "OSM", "v1");
    }

    static ItineraryPreviewResponse validated() {
        var items = List.of(item(1, "Bảo tàng Điêu khắc Chăm Đà Nẵng", "08:15", "09:45", null, 12),
            item(2, "Bảo tàng Đà Nẵng", "09:57", "11:27", null, 20), item(3, "Danh thắng Ngũ Hành Sơn", "11:47", "13:47", 0, null));
        var journey = new ItineraryPreviewResponse.BranchJourney(new ItineraryPreviewResponse.BranchLeg("dn", "KDrive Đà Nẵng", 15, 3.2),
            new ItineraryPreviewResponse.BranchLeg("dn", "KDrive Đà Nẵng", 18, 9.5), 65, 24.7, "14:05");
        return new ItineraryPreviewResponse(Status.VALIDATED, null, List.of("id1", "id2", "id3"), items,
            new ItineraryPreviewResponse.Totals(300, 0, 32, 12000, 3), "f", List.of()).withBranchJourney(journey);
    }

    @Test void aValidatedPlanIsWordedFromItsOwnFiguresWithBranchLegsInTheTotal() {
        var q = read("Gợi ý lịch trình ở Đà Nẵng");
        String reply = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null));
        assertTrue(reply.startsWith("Gợi ý lịch tham quan ngày 14/12/2026 (bạn chưa nêu ngày nên mình lấy ngày mai), xuất phát và quay về KDrive Đà Nẵng, khung 08:00–17:00:"), reply);
        assertTrue(reply.contains("- Rời chi nhánh, lái khoảng 15 phút đến điểm đầu."), reply);
        assertTrue(reply.contains("1. Bảo tàng Điêu khắc Chăm Đà Nẵng: 08:15–09:45, lái ~12 phút tới điểm sau"), reply);
        assertTrue(reply.contains("3. Danh thắng Ngũ Hành Sơn: 11:47–13:47\n"), reply);
        assertTrue(reply.contains("- Về chi nhánh khoảng 14:05. Tổng lái ~65 phút, ~24,7 km (gồm chặng đi và về chi nhánh)."), reply);
        assertFalse(reply.contains("32 phút"), "stop-to-stop totals are not shown as the trip total");
        assertTrue(reply.contains("ước tính của OSRM"));
        assertTrue(reply.contains("mở trang \"Gợi ý lộ trình cho chuyến thuê\"") && reply.contains("nhập lại tiêu chí"), reply);
        assertFalse(reply.contains("Lập hành trình"), "NV4: no menu item of that name any more");
        assertTrue(reply.length() <= 1000, "kept in the chat history: " + reply.length());
    }

    @Test void longPlaceNamesStillFitTheHistoryLimit() {
        String longName = "Khu du lịch sinh thái và văn hóa ".repeat(3).strip();
        String full = ChatItineraryAdvice.reply(read("Gợi ý lịch trình ở Đà Nẵng"),
            new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null));
        assertTrue(full.contains("lái ~12 phút tới điểm sau"), "short plans keep per-leg drive times");
        var items = List.of(item(1, longName, "08:15", "09:45", 10, 12), item(2, longName + " 2", "09:57", "11:27", null, 20),
            item(3, longName + " 3", "11:47", "13:47", null, 15), item(4, longName + " 4", "14:02", "15:02", null, null));
        var journey = new ItineraryPreviewResponse.BranchJourney(new ItineraryPreviewResponse.BranchLeg("dn", "KDrive Đà Nẵng", 15, 3.2),
            new ItineraryPreviewResponse.BranchLeg("dn", "KDrive Đà Nẵng", 18, 9.5), 80, 30, "15:20");
        var plan = new ItineraryPreviewResponse(Status.VALIDATED, null, List.of(), items, null, "f", List.of()).withBranchJourney(journey);
        String reply = ChatItineraryAdvice.reply(read("Gợi ý lịch trình ở Đà Nẵng"), new ItineraryChatPlanner.Outcome(Kind.VALIDATED, plan, "KDrive Đà Nẵng", 1, null));
        assertTrue(reply.contains("(chờ mở cửa 10 phút)"));
        assertTrue(reply.contains("~30 km"));
        assertTrue(reply.contains("4. ") && reply.contains("Về chi nhánh khoảng 15:20"), "every stop and the return stay listed");
        assertTrue(reply.contains("ước tính của OSRM") && reply.contains("Gợi ý lộ trình cho chuyến thuê"), reply);
        assertTrue(reply.length() <= 1000, String.valueOf(reply.length()));
    }

    @Test void otherOutcomesSayWhatHappenedWithoutInventingAPlan() {
        var q = read("Gợi ý lịch trình ở Đà Nẵng ngày 20/12/2026");
        var laterEnd = new ItineraryPreviewResponse.Suggestion(ItineraryPreviewResponse.SUGGEST_LATER_END, "08:00", "18:00", "x", "X", 2);
        var noPlan = new ItineraryPreviewResponse(Status.NO_FEASIBLE_PLAN, null, List.of(), List.of(), null, null, List.of())
            .withSuggestions(List.of(laterEnd));
        String notFound = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.NOT_FOUND, noPlan, "KDrive Đà Nẵng", 3, null));
        assertTrue(notFound.startsWith("Với các điểm gần chi nhánh mình đã thử (3 điểm xuất phát), chưa có lịch nào vừa"), notFound);
        assertTrue(notFound.contains("Khung 08:00–18:00 thì lập được."));
        String none = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.NO_CANDIDATE, null, "KDrive Đà Nẵng", 0, null));
        assertTrue(none.contains("chưa có địa điểm nào đủ giờ mở cửa và thời lượng"));
        String gap = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.NEEDS_DATA, null, "KDrive Đà Nẵng", 1, null));
        assertTrue(gap.contains("dữ liệu địa điểm còn thiếu"));
        String down = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1, ItineraryChatPlanner.BUDGET));
        assertTrue(down.contains("chưa phản hồi kịp") && down.contains("thử lại sau"));
        String routing = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1, ItineraryChatPlanner.ROUTING));
        assertTrue(routing.contains("chưa phản hồi kịp"));
        // A refusal is reported with its own reason, not as a routing delay.
        String refused = ChatItineraryAdvice.reply(q, new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1,
            "Chi nhánh xuất phát chưa có tọa độ được xác nhận."));
        assertTrue(refused.startsWith("Mình chưa lập được lịch tham quan ngày 20/12/2026"), refused);
        assertTrue(refused.contains(": Chi nhánh xuất phát chưa có tọa độ được xác nhận."), refused);
        assertFalse(refused.contains("chưa phản hồi kịp") || refused.contains("thử lại sau"), refused);
        for (String r : List.of(notFound, none, gap, down, refused)) {
            assertTrue(r.contains("ngày 20/12/2026") && r.contains("KDrive Đà Nẵng"), r);
            assertFalse(r.contains("Rời chi nhánh"), r);
        }
    }

    @Test void askBacksGiveAFullExampleSentence() {
        String branch = ChatItineraryAdvice.askBack(Need.ASK_BRANCH, ACTIVE);
        assertTrue(branch.contains("(KDrive Đà Nẵng, KDrive Huế, KDrive Hội An, KDrive Hà Nội)"), branch);
        for (Need n : List.of(Need.ASK_BRANCH, Need.ASK_DATE, Need.ASK_TIME, Need.DATE_OUT_OF_RANGE, Need.TOO_LATE_TODAY))
            assertTrue(ChatItineraryAdvice.askBack(n, ACTIVE).contains("Gợi ý lịch trình 1 ngày xuất phát từ KDrive Đà Nẵng ngày 20/12"), n.name());
    }

    // ---- C-ITIN-CHAT2: questions about which places to visit ----

    /** The three sentences a tester sent on 14/12/2026, word for word. */
    static final List<String> TESTER = List.of("tôi có thể đến những điểm du lịch nào ở đà nẵng để tham quan và chụp ảnh",
        "bạn có thể gợi ý cho tôi 1 vài điểm du lịch ở đà nẵng không", "khi tới đà nẵng tôi có đi những nơi nào du lịch");

    @Test void placesQuestionsAreRecognisedApartFromPlanRequests() {
        for (String m : TESTER) assertEquals(ChatItineraryAdvice.Ask.PLACES, ChatItineraryAdvice.intent(m), m);
        for (String m : List.of("Huế có gì chơi", "Ở Đà Nẵng có chỗ nào để tham quan không", "hội an du lịch ở đâu",
                "giới thiệu vài địa điểm tham quan ở Huế", "Đà Nẵng có gì thú vị", "Gợi ý vài điểm du lịch miễn phí ở Đà Nẵng",
                "điểm tham quan nào ở Huế có phí vào cửa thấp"))
            assertEquals(ChatItineraryAdvice.Ask.PLACES, ChatItineraryAdvice.intent(m), m);
        for (String m : List.of("Gợi ý lịch trình 1 ngày ở Đà Nẵng", "đi chơi Đà Nẵng 1 ngày nên đi đâu"))
            assertEquals(ChatItineraryAdvice.Ask.PLAN, ChatItineraryAdvice.intent(m), m);
    }

    @Test void policyHandoverUsageNegationAndFuelAreNotPlacesQuestions() {
        for (String m : List.of("Đà Nẵng có gì hay về chính sách thuê xe?", "Gợi ý điểm nhận xe ở Đà Nẵng",
                "Thuê xe đi những nơi nào ở Đà Nẵng thì được?", "Không cần gợi ý điểm du lịch, tôi hỏi phí trả xe",
                "trạm xăng ở Đà Nẵng ở đâu", "Cách lưu hành trình đã lập?", "tìm xe 7 chỗ đi du lịch Đà Nẵng",
                "phí đi du lịch xa có tính thêm không", "Đà Nẵng có chi nhánh không", "phí thuê xe đi các điểm du lịch ở Đà Nẵng",
                "giá xe đi chơi những nơi nào ở Huế rẻ nhất"))
            assertNull(ChatItineraryAdvice.intent(m), m);
    }

    static ChatItineraryAdvice.Request places(String message, String sessionDate) {
        String dated = CriteriaResolver.withRelativeDates(message, TODAY, null);
        return ChatItineraryAdvice.readPlaces(message, dated, ACTIVE, NAMES, sessionDate, TODAY, TEN);
    }

    @Test void thePlaceNamedIsTheAreaEvenAfterArrivingWordsAndAPickupDayIsOnlyOneDay() {
        for (String m : TESTER) {
            var r = places(m, null);
            assertEquals(Need.PLAN, r.need(), m);
            assertEquals("dn", r.branchId(), m);
            assertEquals(Source.TEXT, r.branchSource(), m);
            assertEquals(LocalDate.parse("2026-12-14"), r.date(), m);
            assertEquals(Source.DEFAULT, r.dateSource(), m);
            assertEquals(LocalTime.of(8, 0), r.start());
            assertEquals(LocalTime.of(17, 0), r.end());
        }
        // A search from 17/12 to 30/12 lends only its pickup day.
        var withSearch = places(TESTER.get(0), "2026-12-17");
        assertEquals(LocalDate.parse("2026-12-17"), withSearch.date());
        assertEquals(Source.SESSION, withSearch.dateSource());
        // A day or hours said win over the defaults; a day said but unreadable is asked back.
        var said = places("Huế có gì chơi ngày 20/12/2026 buổi chiều", "2026-12-17");
        assertEquals(LocalDate.parse("2026-12-20"), said.date());
        assertEquals(LocalTime.of(13, 0), said.start());
        assertEquals(Need.ASK_DATE, places("Huế có gì chơi ngày 31/02/2027", "2026-12-17").need());
        assertEquals(Need.DATE_OUT_OF_RANGE, places("Huế có gì chơi ngày 10/12/2026", null).need());
        assertEquals(Need.TOO_LATE_TODAY, ChatItineraryAdvice.readPlaces("Huế có gì chơi buổi sáng hôm nay",
            CriteriaResolver.withRelativeDates("Huế có gì chơi buổi sáng hôm nay", TODAY, null), ACTIVE, NAMES, null, TODAY, LocalTime.of(11, 0)).need());
    }

    @Test void noBranchSeveralBranchesOrANegatedPlaceAreAskedBackNeverReplacedBySearchBranch() {
        assertEquals(Need.ASK_AREA, places("Quy Nhơn có gì chơi", "2026-12-17").need());
        assertEquals(Need.ASK_AREA, places("có điểm du lịch nào đẹp không", "2026-12-17").need());
        assertEquals(Need.ASK_ONE_AREA, places("Đà Nẵng và Huế có gì chơi", null).need());
        // Another area joined to the branch is asked back even when the catalog does not know it.
        for (String m : List.of("Đà Nẵng và Quy Nhơn có gì chơi?", "Quy Nhơn hoặc Đà Nẵng có điểm du lịch nào", "Đà Nẵng hay Nha Trang có gì chơi",
                "Gợi ý điểm du lịch ở Đà Nẵng và Quy Nhơn", "điểm du lịch ở Đà Nẵng và Nha Trang?"))
            assertEquals(Need.ASK_ONE_AREA, places(m, null).need(), m);
        assertEquals(Need.PLAN, places("ở Đà Nẵng có điểm nào để tham quan và chụp ảnh", null).need(), "\"và\" after the topic is not another area");
        for (String m : List.of("Gợi ý vài điểm du lịch ở Đà Nẵng và cho tôi biết giờ mở cửa", "điểm du lịch ở Đà Nẵng và gần chi nhánh",
                "điểm du lịch ở Đà Nẵng và miễn phí", "điểm du lịch ở Đà Nẵng và đẹp"))
            assertEquals(Need.PLAN, places(m, null).need(), m + ": a further request, not a second area");
        assertEquals(Need.ASK_AREA, places("ngoài Đà Nẵng còn điểm du lịch nào", null).need());
        assertEquals(Need.ASK_AREA, places("điểm du lịch nào không phải Đà Nẵng", null).need());
        String one = ChatItineraryAdvice.askBack(Need.ASK_ONE_AREA, ACTIVE);
        assertTrue(one.contains("Từ KDrive Huế đến KDrive Đà Nẵng có chỗ nào tham quan"), one);
        assertTrue(ChatItineraryAdvice.askBack(Need.ASK_AREA, ACTIVE).contains("(KDrive Đà Nẵng, KDrive Huế, KDrive Hội An, KDrive Hà Nội)"));
    }

    @Test void everyExampleSentenceWeSuggestIsPlannedWhenSentBack() {
        String asked = ChatItineraryAdvice.askBack(Need.ASK_AREA, ACTIVE);
        String example = asked.substring(asked.indexOf('“') + 1, asked.indexOf('”'));
        assertEquals(ChatItineraryAdvice.Ask.PLAN, ChatItineraryAdvice.intent(example));
        var r = read(example);
        assertEquals(Need.PLAN, r.need(), example);
        assertEquals("dn", r.branchId());
        var plan = ChatItineraryAdvice.placesReply(places(TESTER.get(1), null),
            new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null), null, false);
        String change = plan.substring(plan.lastIndexOf('“') + 1, plan.lastIndexOf('”'));
        var back = read(change);
        assertEquals(Need.PLAN, back.need(), change);
        assertEquals("dn", back.branchId());
        assertEquals(LocalDate.parse("2026-12-14"), back.date());
    }

    static List<ItineraryChatPlanner.Place> near(int n, String name) {
        var out = new java.util.ArrayList<ItineraryChatPlanner.Place>();
        for (int i = 1; i <= n; i++) out.add(new ItineraryChatPlanner.Place("p" + i, name + " " + i, "Bảo tàng", 1.04 + i));
        return out;
    }

    @Test void aPlacesAnswerIsThePlanWithItsAssumptionsAndThePhotoLimitOnlyWhenAsked() {
        var q = places(TESTER.get(0), "2026-12-17");
        String reply = ChatItineraryAdvice.placesReply(q, new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null), null, true);
        assertTrue(reply.startsWith("Mình gợi ý một ngày đi các điểm trong danh mục KDrive quanh KDrive Đà Nẵng.\nGợi ý lịch tham quan ngày 17/12/2026 (ngày nhận xe trong tìm kiếm)"), reply);
        assertTrue(reply.contains("Danh thắng Ngũ Hành Sơn: 11:47–13:47"));
        assertTrue(reply.contains("chưa lọc theo ý này"), "photo wish named");
        assertTrue(reply.contains("“Gợi ý lịch trình 1 ngày xuất phát từ KDrive Đà Nẵng ngày 17/12/2026, từ 8h đến 17h”"), reply);
        assertTrue(reply.length() <= ChatItineraryAdvice.MAX_REPLY, String.valueOf(reply.length()));
        String plain = ChatItineraryAdvice.placesReply(places(TESTER.get(1), null),
            new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null), null, false);
        assertFalse(plain.contains("chụp ảnh"), plain);
        assertFalse(plain.contains("Để tham khảo"), "no list beside a plan");
    }

    @Test void withoutAPlanTheNearbyCatalogPlacesAreListedAsUnchecked() {
        var q = places(TESTER.get(2), null);
        for (var kind : List.of(Kind.NOT_FOUND, Kind.NO_CANDIDATE, Kind.NEEDS_DATA)) {
            String reply = ChatItineraryAdvice.placesReply(q, new ItineraryChatPlanner.Outcome(kind, null, "KDrive Đà Nẵng", 1, null), near(3, "Bảo tàng"), false);
            assertTrue(reply.contains("Để tham khảo, các điểm trong danh mục KDrive cách KDrive Đà Nẵng tối đa 30 km (đường chim bay; chưa kiểm chứng đường đi, giờ mở cửa"), reply);
            assertTrue(reply.contains("\n1. Bảo tàng 1 (Bảo tàng), ~2 km") && reply.contains("\n3. Bảo tàng 3 (Bảo tàng), ~4 km"), reply);
            assertFalse(reply.contains("Rời chi nhánh") || reply.contains(" phút tới điểm sau"), "no drive times for unchecked places");
        }
        String routing = ChatItineraryAdvice.placesReply(q, new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1,
            ItineraryChatPlanner.ROUTING), near(2, "Chợ"), false);
        assertTrue(routing.contains("chưa phản hồi kịp") && routing.contains("1. Chợ 1"), routing);
        // A refusal keeps its own reason and lists nothing; no nearby places means no list either.
        String refused = ChatItineraryAdvice.placesReply(q, new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1,
            "Chi nhánh xuất phát chưa có tọa độ được xác nhận."), near(2, "Chợ"), false);
        assertTrue(refused.contains(": Chi nhánh xuất phát chưa có tọa độ được xác nhận.") && !refused.contains("Để tham khảo"), refused);
        for (var none : java.util.Arrays.asList(List.<ItineraryChatPlanner.Place>of(), null))
            assertFalse(ChatItineraryAdvice.placesReply(q, new ItineraryChatPlanner.Outcome(Kind.NOT_FOUND, null, "KDrive Đà Nẵng", 3, null), none, false)
                .contains("Để tham khảo"));
        String crowded = ChatItineraryAdvice.placesReply(q, new ItineraryChatPlanner.Outcome(Kind.NOT_FOUND, null, "KDrive Đà Nẵng", 3, null),
            near(5, "Khu du lịch sinh thái và văn hóa cộng đồng ven sông rất dài tên ".repeat(3)), true);
        assertTrue(crowded.length() <= ChatItineraryAdvice.MAX_REPLY, String.valueOf(crowded.length()));
        assertTrue(crowded.contains("\n1. ") && crowded.contains("chưa lọc theo ý này"), crowded);
    }

    // ---- Through the chat service ----

    final AtomicInteger calls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    AiDailyQuota quota;
    ChatService service;
    ItineraryChatPlanner planner;

    @BeforeEach void start() throws Exception { build(100); }

    void build(int allowance) throws Exception {
        String answer = JSON.writeValueAsString(Map.of("intent", "ANSWER", "reply", "CHUA_CO", "citations", List.of()));
        var model = new ScriptedChatModel(call -> { calls.incrementAndGet(); return new ScriptedChatModel.Response(200, answer); });
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(ACTIVE);
        quota = new AiDailyQuota(allowance, "10008888", true, Clock.systemUTC());
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(ChatModel.class),
            quota, new ChatVehicleSearch(catalog, mock(RecommendationService.class), CLOCK), new ChatTimings());
        planner = mock(ItineraryChatPlanner.class);
        service.itineraryPlanner(planner);
    }

    ChatService.Answer ask(String message) { return ask(message, null); }

    ChatService.Answer ask(String message, ChatVehicleSearch.Session session) {
        calls.set(0);
        return service.answer(renter, message, List.of(), session, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    void assertBackendAnswer(ChatService.Answer a, int remainingBefore) {
        assertEquals("ANSWER", a.intent());
        assertTrue(a.guards().contains(ChatService.Guard.ITINERARY_ADVICE), a.guards().toString());
        assertTrue(a.guards().contains(ChatService.Guard.ANSWERED_WITHOUT_MODEL));
        assertEquals(List.of(), a.citations());
        assertEquals(0, calls.get(), "no model call");
        assertEquals(remainingBefore, quota.status(renter).remaining(), "no allowance used");
    }

    @Test void aRequestIsPlannedByTheBackendWithoutModelOrAllowance() {
        when(planner.suggest(eq(renter), eq("dn"), eq(LocalDate.parse("2026-12-20")), eq(LocalTime.of(8, 0)), eq(LocalTime.of(17, 0)), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null));
        int before = quota.status(renter).remaining();
        var a = ask("Gợi ý lịch trình 1 ngày ở Đà Nẵng ngày 20/12/2026");
        assertBackendAnswer(a, before);
        assertTrue(a.reply().startsWith("Gợi ý lịch tham quan ngày 20/12/2026, xuất phát và quay về KDrive Đà Nẵng"), a.reply());
        assertTrue(a.reply().contains("Danh thắng Ngũ Hành Sơn"));
        verify(planner).suggest(eq(renter), eq("dn"), any(), any(), any(), any());
    }

    @Test void theChatDeadlineIsTheOnePassedToThePlanner() {
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1, "BUDGET"));
        var deadline = AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT);
        service.answer(renter, "Gợi ý lịch trình ở Đà Nẵng", List.of(), null, deadline);
        verify(planner).suggest(eq(renter), eq("dn"), any(), any(), any(), same(deadline));
    }

    @Test void anExhaustedAllowanceDoesNotStopTheBackendPlan() throws Exception {
        build(1);
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null));
        quota.reserve(renter);
        assertEquals(0, quota.status(renter).remaining());
        var a = ask("Gợi ý lịch trình ở Đà Nẵng");
        assertBackendAnswer(a, 0);
        assertTrue(a.reply().contains("Danh thắng Ngũ Hành Sơn"));
    }

    @Test void anUnclearRequestIsAskedBackAndAFullResentSentenceIsPlanned() {
        var first = ask("nên đi đâu chơi 1 ngày");
        assertBackendAnswer(first, quota.status(renter).remaining());
        assertTrue(first.reply().contains("Bạn xuất phát từ chi nhánh nào"), first.reply());
        verifyNoInteractions(planner);
        when(planner.suggest(any(), eq("hue"), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Huế", 1, null));
        var second = ask("Gợi ý lịch trình 1 ngày xuất phát từ KDrive Huế ngày 20/12/2026, từ 8h đến 17h");
        assertTrue(second.reply().startsWith("Gợi ý lịch tham quan ngày 20/12/2026, xuất phát và quay về KDrive Huế, khung 08:00–17:00"), second.reply());
    }

    @Test void plannerOutcomesOtherThanAPlanAreReportedHonestly() {
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.NO_CANDIDATE, null, "KDrive Huế", 0, null));
        var a = ask("Gợi ý lịch trình ở Huế");
        assertTrue(a.reply().startsWith("Mình chưa lập được lịch tham quan"), a.reply());
        assertFalse(a.reply().contains("Rời chi nhánh"));
    }

    @Test void aTooManyRequestsRefusalReachesTheRenterWithItsOwnWords() {
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.UNAVAILABLE, null, "KDrive Đà Nẵng", 1, "Quá nhiều yêu cầu lập hành trình, vui lòng thử lại sau."));
        var a = ask("Gợi ý lịch trình ở Đà Nẵng ngày 20/12/2026");
        assertTrue(a.reply().contains(": Quá nhiều yêu cầu lập hành trình, vui lòng thử lại sau."), a.reply());
        assertFalse(a.reply().contains("chưa phản hồi kịp"), a.reply());
    }

    @Test void withoutAPlannerTheChatSaysTheFeatureIsOffAndPointsToThePage() {
        service.itineraryPlanner(null);
        var a = ask("Gợi ý lịch trình ở Đà Nẵng");
        assertTrue(a.reply().contains("chưa được bật") && a.reply().contains("Gợi ý lộ trình cho chuyến thuê") && !a.reply().contains("thanh menu"), a.reply());
        assertFalse(a.reply().contains("đăng nhập"));
        assertEquals(0, calls.get());
    }

    @Test void routePlacesVehicleSearchAndKnowledgeKeepTheirOwnPaths() {
        var route = ask("từ KDrive Đà Nẵng đến KDrive Huế có chỗ nào tham quan");
        assertFalse(route.guards().contains(ChatService.Guard.ITINERARY_ADVICE), route.guards().toString());
        assertEquals(List.of("K-D07"), route.citations());
        var policy = ask("Đơn chờ xác nhận được giữ bao lâu?");
        assertFalse(policy.guards().contains(ChatService.Guard.ITINERARY_ADVICE));
        var search = ask("tìm xe ở Đà Nẵng ngày 20/01/2027");
        assertFalse(search.guards().contains(ChatService.Guard.ITINERARY_ADVICE));
        var howTo = ask("Cách lưu hành trình đã lập?");
        assertFalse(howTo.guards().contains(ChatService.Guard.ITINERARY_ADVICE));
        verifyNoInteractions(planner);
    }

    @Test void aGuestOrStaffNeverReachesThePlanner() {
        for (var actor : new Actor[] {null, new Actor("s1", "STAFF", "Staff")}) {
            try {
                service.answer(actor, "Gợi ý lịch trình ở Đà Nẵng", List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
            } catch (RuntimeException refused) {
                // The HTTP API refuses guests (401) and staff (403) before this point; the service must not plan either way.
            }
        }
        verifyNoInteractions(planner);
    }

    @Test void theTesterSentencesAreAnsweredFromTheCatalogEvenDuringAVehicleSearch() {
        var session = new ChatVehicleSearch.Session("2026-12-17", "2026-12-30", "dn", "dn", 4, null, null, null);
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null));
        int before = quota.status(renter).remaining();
        for (String m : TESTER) {
            for (var s : java.util.Arrays.asList(null, session)) {
                var a = ask(m, s);
                assertBackendAnswer(a, before);
                assertTrue(a.reply().startsWith("Mình gợi ý một ngày đi các điểm trong danh mục KDrive quanh KDrive Đà Nẵng."), a.reply());
                assertTrue(a.cards().isEmpty(), "no vehicles listed: " + m);
            }
        }
        verify(planner, times(3)).suggest(eq(renter), eq("dn"), eq(LocalDate.parse("2026-12-17")), eq(LocalTime.of(8, 0)), eq(LocalTime.of(17, 0)), any());
        verify(planner, times(3)).suggest(eq(renter), eq("dn"), eq(LocalDate.parse("2026-12-14")), any(), any(), any());
        verify(planner, never()).nearby(any(), any());
    }

    @Test void whenNoPlanFitsTheChatListsNearbyPlacesFromThePlanner() {
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.NOT_FOUND, null, "KDrive Huế", 3, null));
        when(planner.nearby(renter, "hue")).thenReturn(near(2, "Đại Nội"));
        var a = ask("Huế có gì chơi");
        assertBackendAnswer(a, quota.status(renter).remaining());
        assertTrue(a.reply().contains("1. Đại Nội 1") && a.reply().contains("đường chim bay"), a.reply());
    }

    @Test void aPlaceWithoutABranchIsAskedBackInsteadOfSearchingOrAskingTheModel() {
        var session = new ChatVehicleSearch.Session("2026-12-17", "2026-12-30", "dn", "dn", 4, null, null, null);
        var a = ask("Quy Nhơn có gì chơi", session);
        assertBackendAnswer(a, quota.status(renter).remaining());
        assertTrue(a.reply().contains("Bạn muốn tham quan quanh chi nhánh nào"), a.reply());
        assertTrue(a.cards().isEmpty());
        verifyNoInteractions(planner);
    }

    @Test void everySightseeingAnswerCarriesThePrefillOfTheItineraryButton() {
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.VALIDATED, validated(), "KDrive Đà Nẵng", 1, null));
        var plan = ask("Gợi ý lịch trình 1 ngày ở Đà Nẵng ngày 20/12/2026 từ 9h đến 16h");
        assertEquals(new ChatService.ItineraryLink("dn", "2026-12-20", "09:00", "16:00", "id1"), plan.itinerary(), "first verified stop");
        var places = ask(TESTER.get(1));
        assertEquals(new ChatService.ItineraryLink("dn", "2026-12-14", "08:00", "17:00", "id1"), places.itinerary());
        when(planner.suggest(any(), any(), any(), any(), any(), any()))
            .thenReturn(new ItineraryChatPlanner.Outcome(Kind.NOT_FOUND, null, "KDrive Đà Nẵng", 3, null));
        assertEquals(new ChatService.ItineraryLink("dn", "2026-12-14", "08:00", "17:00", null), ask(TESTER.get(1)).itinerary(),
            "no start place without a verified plan");
        assertEquals(new ChatService.ItineraryLink(null, null, null, null, null), ask("nên đi đâu chơi 1 ngày").itinerary(), "asked back");
        assertNull(ask("Đơn chờ xác nhận được giữ bao lâu?").itinerary(), "other answers have no button");
    }
}
