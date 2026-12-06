package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * P4-M4.4-F2 (website finding 20/11/2026): "tôi muốn nhận xe ngày 11 tháng 10 năm 2026" was not read as a date and
 * the chat fell back to "Mình chưa có thông tin". Dates written in words are read like numeric ones; a date without
 * a year or not on the calendar is explained and the search goes on. The year is never guessed.
 */
class ChatWrittenDateTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneOffset.UTC);
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"));
    RecommendationService recommendations;
    ChatVehicleSearch search;
    AiDailyQuota quota;
    ChatService service;

    @BeforeEach
    void start() {
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        recommendations = mock(RecommendationService.class);
        search = new ChatVehicleSearch(catalog, recommendations, CLOCK);
        quota = new AiDailyQuota(6, "10008888", true, Clock.systemUTC());
        // No chat model: every answer below must come from the backend alone.
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB),
            new StaticListableBeanFactory().getBeanProvider(QwenChatModel.class), quota, search, new ChatTimings());
    }

    static ChatVehicleSearch.Session asked(String field) {
        return new ChatVehicleSearch.Session(null, null, null, null, null, null, null, field);
    }

    AiRequestDeadline deadline() { return AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT); }

    @Test
    void writtenFullDatesAreReadLikeNumericOnes() {
        for (String text : List.of("ngày 25 tháng 12 năm 2026", "Ngày 25 Tháng 12 Năm 2026", "25 tháng 12 năm 2026",
                "25 tháng 12, 2026", "25 tháng 12 2026", "ngay 25 thang 12 nam 2026", "NGÀY 25 THÁNG 12 NĂM 2026",
                Normalizer.normalize("ngày 25 tháng 12 năm 2026", Normalizer.Form.NFD), "25/12/2026", "2026-12-25"))
            assertEquals(List.of("2026-12-25"), CriteriaResolver.fullDates(text), text);
        assertEquals(List.of("2026-12-25", "2026-12-28"),
            CriteriaResolver.fullDates("từ ngày 25 tháng 12 năm 2026 đến 28/12/2026"));
        assertEquals(List.of("2026-12-05"), CriteriaResolver.fullDates("nhận ngày 5 tháng 12 năm 2026 nhé"));
    }

    @Test
    void noYearAndDaysOffTheCalendarAreNotReadAsDates() {
        for (String text : List.of("ngày 11 tháng 10", "11 tháng 10", "11/10", "nhận 11/10 nhé"))  {
            assertEquals(List.of(), CriteriaResolver.fullDates(text), text);
            assertTrue(CriteriaResolver.hasDateWithoutYear(text), text);
        }
        for (String text : List.of("31 tháng 2 năm 2026", "31/02/2026", "ngày 30 tháng 13 năm 2026")) {
            assertEquals(List.of(), CriteriaResolver.fullDates(text), text);
            assertTrue(CriteriaResolver.hasInvalidFullDate(text), text);
        }
        for (String text : List.of("ngày 11 tháng 10 năm 2026", "11/10/2026", "4 người", "3 triệu", "xe 7 chỗ"))
            assertFalse(CriteriaResolver.hasDateWithoutYear(text) || CriteriaResolver.hasInvalidFullDate(text), text);
    }

    @Test
    void aWrittenDateAnswersTheAskedFieldWithoutTheModel() {
        var a = service.answer(renter, "tôi muốn nhận xe ngày 25 tháng 12 năm 2026", List.of(), asked("pickupDate"), deadline());
        assertEquals("ASK_MISSING", a.intent());
        assertEquals("2026-12-25", a.criteria().pickupDate());
        assertEquals("returnDate", a.criteria().askedField());
        assertEquals(List.of(ChatService.Guard.ANSWERED_WITHOUT_MODEL), a.guards());
        assertEquals(6, quota.status(renter).remaining());
    }

    @Test
    void theWebsiteCaseAWrittenPastDayIsRefusedAtOnce() {
        var a = service.answer(renter, "tôi muốn nhận xe ngày 11 tháng 10 năm 2026", List.of(), asked("pickupDate"), deadline());
        assertEquals("ASK_MISSING", a.intent());
        assertTrue(a.reply().startsWith("Ngày nhận 11/10/2026 đã qua"), a.reply());
        assertNull(a.criteria().pickupDate());
        assertEquals("pickupDate", a.criteria().askedField());
    }

    @Test
    void aPassedDayWithoutYearAsksToConfirmNextYearAndTheSearchGoesOn() {
        // TS1-CHATYEAR: on 20/11/2026 "11 tháng 10" of this year has passed; the chat proposes 11/10/2027, never guesses it.
        var a = service.answer(renter, "ngày 11 tháng 10", List.of(), asked("pickupDate"), deadline());
        assertEquals("ASK_MISSING", a.intent());
        assertEquals("Ngày 11/10 năm nay đã qua. Bạn muốn ngày 11/10/2027 phải không? Nếu đúng, bạn ghi đủ ngày/tháng/năm, ví dụ 11/10/2027. "
            + ChatVehicleSearch.question(List.of("pickupDate", "returnDate", "pickupBranchId"), active), a.reply());
        assertNull(a.criteria().pickupDate());
        assertEquals("pickupDate", a.criteria().askedField());
        assertEquals(List.of(ChatService.Guard.ANSWERED_WITHOUT_MODEL), a.guards());
        assertEquals(6, quota.status(renter).remaining());

        var confirmed = service.answer(renter, "đúng, ngày 11/10/2027", List.of(), asked("pickupDate"), deadline());
        assertEquals("2027-10-11", confirmed.criteria().pickupDate());
        assertEquals("returnDate", confirmed.criteria().askedField());
        // RT-CHAT-DAY-FREE: only the read-only day check may run before the trip is known; no full search.
        verify(recommendations, atLeast(0)).chatAvailable(any(), any());
        verifyNoMoreInteractions(recommendations);
    }

    @Test
    void aComingDayWithoutYearIsThisYearWithoutAsking() {
        // TS1-CHATYEAR (website 30/11/2026: "đúng vậy là ngày 20/12" was asked for its year again).
        var a = service.answer(renter, "trả 28/11", List.of(),
            new ChatVehicleSearch.Session("2026-11-25", null, null, null, null, null, null, "returnDate"), deadline());
        assertEquals("2026-11-25", a.criteria().pickupDate(), "the pickup day already given is kept");
        assertEquals("2026-11-28", a.criteria().returnDate());
        assertEquals("pickupBranchId", a.criteria().askedField());
        assertFalse(a.reply().contains("chưa có năm"), a.reply());
        assertEquals(List.of(ChatService.Guard.ANSWERED_WITHOUT_MODEL), a.guards());

        var today = service.answer(renter, "nhận ngày 20 tháng 11", List.of(), asked("pickupDate"), deadline());
        assertEquals("2026-11-20", today.criteria().pickupDate(), "today itself is a coming day");
        var december = service.answer(renter, "20/12", List.of(), asked("pickupDate"), deadline());
        assertEquals("2026-12-20", december.criteria().pickupDate());
        // RT-CHAT-DAY-FREE: only the read-only day check may run before the trip is known; no full search.
        verify(recommendations, atLeast(0)).chatAvailable(any(), any());
        verifyNoMoreInteractions(recommendations);
    }

    @Test
    void aBareReturnDayIsReadInThePickupMonth() {
        // TS1-CHATDAY (website 30/11/2026): "ngày 20/12 tôi muốn thuê xe và trả vào ngày 22, với giá tầm khoảng 3 triệu".
        var today = java.time.LocalDate.of(2026, 11, 30);
        String website = CriteriaResolver.withRelativeDates(
            "ngày 20/12 tôi muốn thuê xe và trả vào ngày 22 , với giá tầm khoảng 3 triệu , có xe nào trong khoảng thời gian đó tôi có thể thuê không", today);
        assertEquals(List.of("2026-12-20", "2026-12-22"), CriteriaResolver.fullDates(website), website);
        assertTrue(website.contains("trả vào ngày 22/12/2026"), website);
        assertTrue(website.contains("3 triệu"), website);
        // Into the next month, and the pickup day kept in the search when the message has no full date.
        assertEquals("nhận 28/12/2026, trả ngày 02/01/2027", CriteriaResolver.withRelativeDates("nhận 28/12, trả ngày 2", today));
        assertEquals("trả ngày 22/12/2026", CriteriaResolver.withRelativeDates("trả ngày 22", today, "2026-12-20"));
        // Not read: no pickup day, the pickup day itself, a day not on that calendar, counts and money after "ngày".
        assertEquals("trả ngày 22", CriteriaResolver.withRelativeDates("trả ngày 22", today, null));
        assertEquals("nhận 20/12/2026 trả ngày 20", CriteriaResolver.withRelativeDates("nhận 20/12 trả ngày 20", today));
        assertEquals("nhận 30/01/2027 trả ngày 31/01/2027", CriteriaResolver.withRelativeDates("nhận 30/01/2027 trả ngày 31", today));
        assertEquals("nhận 31/01/2027 trả ngày 30", CriteriaResolver.withRelativeDates("nhận 31/01/2027 trả ngày 30", today), "no 30/02");
        assertEquals("nhận 20/12/2026, mỗi ngày 2 người", CriteriaResolver.withRelativeDates("nhận 20/12, mỗi ngày 2 người", today));
        assertEquals("nhận 20/12/2026, ngày 25/12/2026", CriteriaResolver.withRelativeDates("nhận 20/12, ngày 25 tháng 12", today));

        var answer = service.answer(renter, "trả vào ngày 22", List.of(),
            new ChatVehicleSearch.Session("2026-12-20", null, null, null, null, null, null, "returnDate"), deadline());
        assertEquals("2026-12-22", answer.criteria().returnDate());
        assertEquals("pickupBranchId", answer.criteria().askedField());
        assertEquals(List.of(ChatService.Guard.ANSWERED_WITHOUT_MODEL), answer.guards());
    }

    @Test
    void yearRulesOnTheirOwn() {
        var today = java.time.LocalDate.of(2026, 11, 30);
        assertEquals("thuê xe ngày 20/12/2026 nhé", CriteriaResolver.withYears("thuê xe ngày 20/12 nhé", today));
        assertEquals("ngày 30/11/2026", CriteriaResolver.withYears("ngày 30 tháng 11", today));
        assertEquals("từ 20/12/2026 đến 25/12/2026", CriteriaResolver.withYears("từ 20/12 đến 25/12", today));
        // A full date, a passed day and a day not on this year's calendar are left as written.
        assertEquals("20/12/2027", CriteriaResolver.withYears("20/12/2027", today));
        assertEquals("ngày 05/01", CriteriaResolver.withYears("ngày 05/01", today));
        assertEquals("ngày 31/02", CriteriaResolver.withYears("ngày 31/02", today));
        assertEquals("4 người, 3 triệu", CriteriaResolver.withYears("4 người, 3 triệu", today));
        // Late in the year an early-year day is asked about, never moved silently.
        assertEquals(java.time.LocalDate.of(2026, 1, 5), CriteriaResolver.pastDayWithoutYear("thuê ngày 5/1", today));
        assertNull(CriteriaResolver.pastDayWithoutYear("thuê ngày 5/12", today));
        assertNull(CriteriaResolver.pastDayWithoutYear("thuê ngày 05/01/2027", today));
        assertEquals("Ngày 05/01 năm nay đã qua. Bạn muốn ngày 05/01/2027 phải không? Nếu đúng, bạn ghi đủ ngày/tháng/năm, ví dụ 05/01/2027. ",
            ChatVehicleSearch.dateProblem("ngày 5/1", today));
        assertEquals("Ngày bạn ghi chưa có năm. ", ChatVehicleSearch.dateProblem("ngày 29/02", today), "not on this year's calendar");
        // The website message of 30/11/2026, as the chat hands it to the model and the rules.
        String website = CriteriaResolver.withRelativeDates("ngày 20/12 tôi muốn thuê xe 4 chỗ , ngày hôm đó có xe nào rảnh không", today);
        assertEquals("ngày 20/12/2026 tôi muốn thuê xe 4 chỗ , ngày hôm đó có xe nào rảnh không", website);
        assertEquals(List.of("2026-12-20"), CriteriaResolver.fullDates(website));
        assertFalse(CriteriaResolver.hasDateWithoutYear(website));
    }

    @Test
    void aDayNotOnTheCalendarIsExplainedNotMoved() {
        var a = service.answer(renter, "31 tháng 2 năm 2027", List.of(), asked("pickupDate"), deadline());
        assertEquals("Ngày bạn ghi không có trên lịch. " + ChatVehicleSearch.question(List.of("pickupDate", "returnDate", "pickupBranchId"), active), a.reply());
        assertNull(a.criteria().pickupDate());
    }

    @Test
    void outsideADateQuestionTheBackendDoesNotAnswerAlone() {
        // Asked for the party size, a date without a year is not a plain answer: the model is still needed (off here).
        var off = assertThrows(com.carrental.exception.DomainException.class,
            () -> service.answer(renter, "ngày 11 tháng 10", List.of(), asked("passengers"), deadline()));
        assertEquals(503, off.status.value());
        assertEquals(6, quota.status(renter).remaining());
    }
}
