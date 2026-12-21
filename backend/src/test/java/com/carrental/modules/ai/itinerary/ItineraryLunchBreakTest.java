package com.carrental.modules.ai.itinerary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.carrental.modules.ai.itinerary.ItinerarySearchTest.*;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.LunchBreak;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.ScheduleItem;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.modules.location.service.VisitMetadata;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * ITIN-Q-2 (Q4 approved 17/12/2026): optional 60-minute lunch break starting between 11:00 and 13:30, off by
 * default, preview only. Expected times below are worked out by hand from the visit lengths and the 10-minute legs.
 */
class ItineraryLunchBreakTest {
    static final LocalDate WEDNESDAY = LocalDate.parse("2027-02-10");

    /** A place open on the trip day from {@code open} to {@code close} (null: all day), with the given visit length. */
    static PublicView place(String id, int n, int minutes, String open, String close) {
        var ev = new VisitMetadata.Evidence("https://example.invalid/x", Instant.parse("2027-01-01T00:00:00Z"));
        var hours = open == null ? new VisitMetadata.Hours(VisitMetadata.State.OPEN_24H, List.of())
            : new VisitMetadata.Hours(VisitMetadata.State.INTERVALS, List.of(new VisitMetadata.Interval(open, close, false)));
        var meta = new VisitMetadata("Asia/Ho_Chi_Minh", Map.of(DayOfWeek.WEDNESDAY, hours), Map.of(), minutes, ev, ev);
        return new PublicView(id, "x", "x", "Điểm " + id, new BigDecimal("16." + (1000 + n)), new BigDecimal("108." + (2000 + n)), meta);
    }

    static Facts hourVisits(String... ids) {
        var views = new ArrayList<PublicView>();
        for (int i = 0; i < ids.length; i++) views.add(place(ids[i], i + 1, 60, null, null));
        return complete(views, 600);
    }

    static ItineraryPreviewResponse run(Facts facts, String start, String end, boolean lunch) {
        return service(facts, mock(LocationService.class)).preview(USER,
            new ItineraryPreviewRequest(WEDNESDAY, start, end, "s", null, null, false, lunch));
    }

    static List<String> times(ItineraryPreviewResponse r) {
        return r.items().stream().map(i -> i.arrival() + "-" + i.departure()).toList();
    }

    @Test void lunchOffKeepsThePlanAndFingerprintOfBefore() {
        var facts = hourVisits("s", "a", "b", "c");
        var off = run(facts, "09:00", "17:00", false);
        var legacy = service(facts, mock(LocationService.class)).preview(USER,
            new ItineraryPreviewRequest(WEDNESDAY, "09:00", "17:00", "s", null));
        assertEquals(Status.VALIDATED, off.status());
        assertNull(off.lunchBreak());
        assertEquals(legacy.fingerprint(), off.fingerprint());
        assertEquals(legacy.items(), off.items());
        assertFalse(off.fingerprint().startsWith("preview-"));
        assertEquals(List.of("09:00-10:00", "10:10-11:10", "11:20-12:20", "12:30-13:30"), times(off));
    }

    /**
     * s 09:00-10:00, a 10:10-11:10. A break after a (11:10-12:10) has no idle time and ends the day at 14:30; after s
     * it would wait until 11:00 and end at 15:30. After b or c also ends at 14:30: the earlier position wins the tie.
     */
    @Test void breakGoesWhereTheDayEndsEarliestAndShiftsTheLaterStops() {
        var r = run(hourVisits("s", "a", "b", "c"), "09:00", "17:00", true);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("s", "a", "b", "c"), r.orderedLocationIds());
        assertEquals(new LunchBreak(2, "11:10", "12:10", 60, 0), r.lunchBreak());
        assertEquals(List.of("09:00-10:00", "10:10-11:10", "12:20-13:20", "13:30-14:30"), times(r));
        assertTrue(r.fingerprint().startsWith("preview-lunch:"), "a lunch plan is preview only");
        assertEquals(0, r.totals().totalWaitMinutes(), "lunch is not counted as waiting for opening hours");
    }

    /**
     * 08:00-12:00: without a break s, a, b fit (b ends 11:20). With the break, b would push it to 11:20-12:20, past
     * 12:00, so the plan keeps s and a and waits from 10:10 until the break starts at 11:00.
     */
    @Test void breakCanCostAStopAndReportsTheIdleTimeBeforeIt() {
        var facts = hourVisits("s", "a", "b");
        assertEquals(List.of("s", "a", "b"), run(facts, "08:00", "12:00", false).orderedLocationIds());
        var r = run(facts, "08:00", "12:00", true);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("s", "a"), r.orderedLocationIds());
        assertEquals(new LunchBreak(2, "11:00", "12:00", 60, 50), r.lunchBreak());
        assertEquals(List.of("08:00-09:00", "09:10-10:10"), times(r));
    }

    @Test void breakBeforeTheFirstVisitWhenTheDayStartsAtLunchTime() {
        // Starting at 12:30 with a 90-minute first visit: only a break before it can start by 13:30.
        var views = List.of(place("s", 1, 90, null, null), place("a", 2, 30, null, null));
        var r = run(complete(views, 600), "12:30", "17:00", true);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(new LunchBreak(0, "12:30", "13:30", 60, 0), r.lunchBreak());
        assertEquals(List.of("13:30-15:00", "15:10-15:40"), times(r));
    }

    @Test void windowsThatCannotHoldTheBreakAreRejected() {
        var facts = hourVisits("s", "a");
        for (var window : List.of(new String[]{"13:31", "17:00"}, new String[]{"08:00", "11:59"},
                new String[]{"12:00", "12:59"})) {
            var error = assertThrows(DomainException.class, () -> run(facts, window[0], window[1], true));
            assertEquals(HttpStatus.BAD_REQUEST, error.status, String.join("-", window));
            assertTrue(error.getMessage().contains("nghỉ trưa"), error.getMessage());
        }
        assertEquals(Status.VALIDATED, run(facts, "13:30", "17:00", true).status(), "13:30 is the last allowed start");
        assertEquals(Status.VALIDATED, run(facts, "08:00", "12:00", true).status(), "a break ending at 12:00 fits");
    }

    /**
     * s is open 09:00-14:00 and takes five hours: before it the visit would end after closing, after it the break
     * would start at 14:00, after 13:30. Without the break the same day is feasible.
     */
    @Test void noPlaceForTheBreakIsAnInfeasiblePlanWithItsReason() {
        var facts = complete(List.of(place("s", 1, 300, "09:00", "14:00"), place("a", 2, 30, null, null)), 600);
        assertEquals(Status.VALIDATED, run(facts, "09:00", "17:00", false).status());
        var r = run(facts, "09:00", "17:00", true);
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        assertNull(r.lunchBreak());
        assertTrue(r.notices().stream().anyMatch(n -> n.contains("nghỉ trưa 60 phút bắt đầu trong 11:00–13:30")),
            String.join(" | ", r.notices()));
    }

    /**
     * Codex review 17/12: a stop that held the break on its own is not blamed for an order that fails later. s alone
     * fits (break 12:30-13:30, s 13:30-15:00), but a closes at 14:45, so s, a only fails because of the break.
     */
    @Test void aLunchFailureIsBlamedOnTheStopAddedNotOnTheStart() {
        var facts = complete(List.of(place("s", 1, 90, null, null), place("a", 2, 30, "08:00", "14:45")), 600);
        assertEquals(List.of("12:30-14:00", "14:10-14:40"), times(run(facts, "12:30", "17:00", false)));
        var r = run(facts, "12:30", "17:00", true);
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        var why = String.join(" | ", r.notices());
        assertFalse(why.contains("riêng điểm đầu"), why);
        assertTrue(why.contains("nghỉ trưa 60 phút bắt đầu trong 11:00–13:30: Điểm a"), why);
    }

    /** A service whose branch "br" is 10 minutes from s, and every place 20 minutes back to it. */
    static com.carrental.modules.ai.itinerary.service.ItineraryPreviewService withBranch(Facts facts) {
        var branch = new BranchService.Coordinates("br", "Chi nhánh", "ACTIVE", new BigDecimal("16.2"), new BigDecimal("108.3"), 0);
        facts.byPoint.put("16.2,108.3", "BRANCH");
        facts.leg("BRANCH", "s", 2000, 600);
        for (String id : facts.views.keySet()) facts.leg(id, "BRANCH", 3000, 1200);
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("br")).thenReturn(branch);
        var locations = mock(LocationService.class);
        when(locations.activeCatalog(USER)).thenAnswer(a -> List.copyOf(facts.views.values()));
        var routing = mock(com.carrental.modules.ai.routing.OsrmRoutingClient.class);
        when(routing.route(anyList(), any(com.carrental.modules.ai.AiRequestDeadline.class)))
            .thenAnswer(a -> facts.route(a.getArgument(0)));
        return new com.carrental.modules.ai.itinerary.service.ItineraryPreviewService(locations, routing, CLOCK, branches);
    }

    /**
     * Codex review 17/12: branch 07:50 -> s 08:00-09:00 -> a 09:10-10:10 -> break 11:00-12:00 (50 minutes idle) ->
     * branch 12:20. A break after s or before it would end the visits at 13:10 or 14:10.
     */
    @Test void returnLegFollowsABreakAfterTheLastStop() {
        var service = withBranch(hourVisits("s", "a"));
        var r = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "07:50", "12:20", "s", null, "br", true, true));
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(new LunchBreak(2, "11:00", "12:00", 60, 50), r.lunchBreak());
        assertEquals(List.of("08:00-09:00", "09:10-10:10"), times(r));
        assertEquals("12:20", r.branchJourney().finishTime());
        var late = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "07:50", "12:19", "s", null, "br", true, true));
        assertEquals(Status.NO_FEASIBLE_PLAN, late.status(), "the return is driven after the break, not after a");
    }

    /** With a return to the branch and the break between stops, the return follows the last visit. */
    @Test void returnLegAfterABreakBetweenStops() {
        var service = withBranch(hourVisits("s", "a"));
        // Branch 09:50 -> s 10:00-11:00 -> a 11:10-12:10 -> break 12:10-13:10 -> branch 13:30. A break after s would
        // also end the visits at 13:10 (s ends 11:00, break 11:00-12:00, a 12:10-13:10): equal, so the earlier one.
        var r = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "09:50", "13:30", "s", null, "br", true, true));
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(new LunchBreak(1, "11:00", "12:00", 60, 0), r.lunchBreak());
        assertEquals(List.of("10:00-11:00", "12:10-13:10"), times(r));
        assertEquals("13:30", r.branchJourney().finishTime());
        assertTrue(r.fingerprint().startsWith("preview-lunch:"));

        var late = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "09:50", "13:29", "s", null, "br", true, true));
        assertEquals(Status.NO_FEASIBLE_PLAN, late.status(), "one minute short for the return after the break");
    }

    /** The break's own times are facts an explanation may state; times that are no fact are still rejected. */
    @Test void explanationMayStateTheBreakTimesOnly() {
        var r = run(hourVisits("s", "a", "b", "c"), "09:00", "17:00", true);
        String text = "Lịch có nghỉ trưa 60 phút từ 11:10 đến 12:10 sau điểm thứ 2, rồi tiếp tục tham quan.";
        assertTrue(com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.faithful(r, text));
        assertFalse(com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.faithful(r,
            text.replace("12:10", "12:15")), "a made-up end time");
        assertFalse(com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.faithful(
            r.withLunchBreak(null), text), "12:10 is only a fact because of the break");
    }

    @Test void explanationTemplateMentionsTheBreak() {
        var r = run(hourVisits("s", "a", "b", "c"), "09:00", "17:00", true);
        var plan = com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.plan(r);
        var text = com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.templateSummary(r);
        assertTrue(text.contains("Nghỉ trưa 60 phút từ 11:10 đến 12:10"), text);
        assertTrue(plan.contains("11:10") && plan.contains("12:10"), "break times are facts the explanation may use");
    }

    static ScheduleItem item(ItineraryPreviewResponse r, String id) {
        return r.items().stream().filter(i -> i.locationId().equals(id)).findFirst().orElseThrow();
    }
}
