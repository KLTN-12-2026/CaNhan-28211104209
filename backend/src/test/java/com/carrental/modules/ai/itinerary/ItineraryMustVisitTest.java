package com.carrental.modules.ai.itinerary;

import static com.carrental.modules.ai.itinerary.ItineraryLunchBreakTest.*;
import static com.carrental.modules.ai.itinerary.ItinerarySearchTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.LunchBreak;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.modules.location.service.VisitMetadata;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * ITIN-Q-3A (approved 17/12/2026): up to two places the customer must visit and up to twenty to leave out. Places
 * are 60-minute visits open all day with 10-minute legs (see {@link ItineraryLunchBreakTest#hourVisits}); a, b, c...
 * lie ever farther from s, so with equal travel the plan with the smaller IDs wins. Times are worked out by hand.
 */
class ItineraryMustVisitTest {

    static ItineraryPreviewResponse run(Facts facts, String start, String end, List<String> must, List<String> excluded) {
        return service(facts, mock(LocationService.class)).preview(USER,
            new ItineraryPreviewRequest(WEDNESDAY, start, end, "s", null, null, false, false, must, excluded));
    }

    static void rejected(Facts facts, List<String> must, List<String> excluded, String words) {
        var e = assertThrows(DomainException.class, () -> run(facts, "09:00", "17:00", must, excluded));
        assertEquals(HttpStatus.BAD_REQUEST, e.status);
        assertTrue(e.getMessage().contains(words), e.getMessage());
    }

    @Test void noListsKeepThePlanAndFingerprintOfBefore() {
        var facts = hourVisits("s", "a", "b", "c", "d");
        var before = run(facts, "09:00", "12:30", null, null);
        var empty = run(facts, "09:00", "12:30", List.of(), List.of());
        assertEquals(List.of("s", "a", "b"), before.orderedLocationIds());
        assertEquals(before.fingerprint(), empty.fingerprint());
        assertEquals(before.fingerprint(), ItineraryLunchBreakTest.run(facts, "09:00", "12:30", false).fingerprint());
    }

    /** Three stops fit 09:00-12:30. Without a must-visit the plan is s, a, b; with d it is s, a, d (a < d). */
    @Test void aMustVisitPlaceIsInThePlan() {
        var r = run(hourVisits("s", "a", "b", "c", "d"), "09:00", "12:30", List.of("d"), null);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("s", "a", "d"), r.orderedLocationIds());
        assertEquals(List.of("09:00-10:00", "10:10-11:10", "11:20-12:20"), times(r));
        assertEquals(List.of("d"), r.criteria().mustVisitIds());
        assertNotEquals(run(hourVisits("s", "a", "b", "c", "d"), "09:00", "12:30", null, null).fingerprint(),
            run(hourVisits("s", "a", "d"), "09:00", "12:30", List.of("d"), null).fingerprint(),
            "the constraints are part of the fingerprint");
    }

    /** s and nine others: the cap keeps the seven nearest, but a must-visit place takes its slot first. */
    @Test void aFarMustVisitPlaceIsKeptPastTheCap() {
        var facts = hourVisits("s", "a", "b", "c", "d", "e", "f", "g", "h", "i");
        assertFalse(run(facts, "09:00", "12:30", null, null).candidateSet().candidateIds().contains("i"));
        var r = run(facts, "09:00", "12:30", List.of("i"), null);
        assertEquals(List.of("s", "i"), r.candidateSet().candidateIds().subList(0, 2));
        assertEquals(8, r.candidateSet().candidateIds().size());
        assertEquals(List.of("s", "a", "i"), r.orderedLocationIds());
    }

    @Test void excludedPlacesAreLeftOut() {
        var r = run(hourVisits("s", "a", "b", "c", "d"), "09:00", "12:30", null, List.of("a"));
        assertEquals(List.of("s", "b", "c"), r.orderedLocationIds());
        assertFalse(r.candidateSet().candidateIds().contains("a"));
        assertEquals(List.of("a"), r.criteria().excludedIds());
    }

    /** 09:00-11:20 holds two stops only, so s, a, b is impossible; adding an hour at the end makes it fit. */
    @Test void mustVisitPlacesThatDoNotFitTogetherGiveNoPlanAndAKeptSuggestion() {
        var r = run(hourVisits("s", "a", "b", "c"), "09:00", "11:20", List.of("a", "b"), null);
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        var why = String.join(" | ", r.notices());
        assertTrue(why.contains("điểm phải ghé") && why.contains("Điểm a") && why.contains("Điểm b"), why);
        assertTrue(r.suggestions().stream().anyMatch(s -> s.kind().equals(ItineraryPreviewResponse.SUGGEST_LATER_END)
            && s.endTime().equals("12:20") && s.locationCount() == 3), r.suggestions().toString());
        assertTrue(r.suggestions().stream().noneMatch(s -> List.of("a", "b").contains(s.startLocationId())),
            "a must-visit place is never offered as the start");
    }

    @Test void anExcludedPlaceIsNeverASuggestedStart() {
        // c and d are closed on the day: no plan from s; b is the only other start left once a is excluded.
        var facts = complete(List.of(place("s", 1, 60, "09:00", "09:30"), place("a", 2, 60, null, null),
            place("b", 3, 60, null, null), place("c", 4, 60, null, null)), 600);
        var r = run(facts, "09:00", "17:00", null, List.of("a"));
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        assertFalse(r.suggestions().isEmpty(), "b or c can start a plan");
        assertTrue(r.suggestions().stream().noneMatch(s -> "a".equals(s.startLocationId())), r.suggestions().toString());
    }

    @Test void wrongListsAreRejected() {
        var facts = hourVisits("s", "a", "b", "c");
        rejected(facts, List.of("a", "b", "c"), null, "tối đa 2");
        rejected(facts, List.of("s"), null, "điểm đầu");
        rejected(facts, null, List.of("s"), "điểm đầu");
        rejected(facts, List.of("a"), List.of("a"), "vừa phải ghé vừa bỏ qua");
        rejected(facts, List.of("a", "a"), null, "trùng");
        rejected(facts, List.of("zz"), null, "không có trong danh mục");
        rejected(facts, null, List.of("zz"), "không có trong danh mục");
        var many = new ArrayList<String>();
        for (int i = 0; i < 21; i++) many.add("x" + i);
        rejected(facts, null, many, "tối đa 20");
    }

    @Test void aMustVisitPlaceWithoutVerifiedFactsNeedsDataAndAClosedOneHasNoPlan() {
        var ev = new VisitMetadata.Evidence("https://example.invalid/x", Instant.parse("2027-01-01T00:00:00Z"));
        var noDuration = new PublicView("n", "x", "x", "Điểm n", new BigDecimal("16.1009"), new BigDecimal("108.2009"),
            new VisitMetadata("Asia/Ho_Chi_Minh", Map.of(DayOfWeek.WEDNESDAY, new VisitMetadata.Hours(VisitMetadata.State.OPEN_24H, List.of())),
                Map.of(), null, ev, ev));
        var closed = new PublicView("k", "x", "x", "Điểm k", new BigDecimal("16.1008"), new BigDecimal("108.2008"),
            new VisitMetadata("Asia/Ho_Chi_Minh", Map.of(DayOfWeek.WEDNESDAY, new VisitMetadata.Hours(VisitMetadata.State.CLOSED, List.of())),
                Map.of(), 60, ev, ev));
        var facts = complete(List.of(place("s", 1, 60, null, null), place("a", 2, 60, null, null), noDuration, closed), 600);
        var data = run(facts, "09:00", "17:00", List.of("n"), null);
        assertEquals(Status.NEEDS_DATA, data.status());
        assertTrue(String.join(" | ", data.notices()).contains("Điểm n"), data.notices().toString());
        var shut = run(facts, "09:00", "17:00", List.of("k"), null);
        assertEquals(Status.NO_FEASIBLE_PLAN, shut.status());
        assertTrue(String.join(" | ", shut.notices()).contains("Điểm k") && String.join(" | ", shut.notices()).contains("đóng cửa"),
            shut.notices().toString());
    }

    /**
     * Branch 07:50 -> s 08:00-09:00 -> a 09:10-10:10 -> c 10:20-11:20 -> break 11:20-12:20 -> branch 12:40. Four stops
     * cannot return by 13:00, so without c required the plan is s, a, b with the same times.
     */
    @Test void mustVisitWorksWithLunchAndTheReturnLeg() {
        var service = withBranch(hourVisits("s", "a", "b", "c"));
        var plain = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "07:50", "13:00", "s", null, "br", true, true, null, null));
        assertEquals(List.of("s", "a", "b"), plain.orderedLocationIds());
        var r = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "07:50", "13:00", "s", null, "br", true, true, List.of("c"), null));
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("s", "a", "c"), r.orderedLocationIds());
        assertEquals(new LunchBreak(3, "11:20", "12:20", 60, 0), r.lunchBreak());
        assertEquals("12:40", r.branchJourney().finishTime());
    }

    @Test void explanationTemplateNamesTheMustVisitPlaces() {
        var r = run(hourVisits("s", "a", "b", "c", "d"), "09:00", "12:30", List.of("d"), null);
        var text = com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.templateSummary(r);
        assertTrue(text.contains("Lịch gồm điểm bạn chọn phải ghé: Điểm d."), text);
        var plain = run(hourVisits("s", "a", "b", "c", "d"), "09:00", "12:30", null, null);
        assertFalse(com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainerTestAccess.templateSummary(plain)
            .contains("phải ghé"));
    }

    /** Save re-checks the constraints: the order must still hold every must-visit place and no excluded one. */
    @Test void saveRechecksTheConstraintsAndTheirFingerprint() {
        var facts = hourVisits("s", "a", "b", "c", "d");
        var svc = service(facts, mock(LocationService.class));
        var r = svc.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "09:00", "12:30", "s", null, null, false, false, List.of("d"), List.of("b")));
        assertEquals(List.of("s", "a", "d"), r.orderedLocationIds());
        var ok = svc.revalidateOrderedLocations(USER, WEDNESDAY, "09:00", "12:30", "s", null, r.orderedLocationIds(),
            r.fingerprint(), List.of("d"), List.of("b"));
        assertEquals(r.fingerprint(), ok.fingerprint());
        assertEquals(List.of("d"), ok.criteria().mustVisitIds());
        var stripped = assertThrows(DomainException.class, () -> svc.revalidateOrderedLocations(USER, WEDNESDAY, "09:00", "12:30",
            "s", null, r.orderedLocationIds(), r.fingerprint(), List.of(), List.of()));
        assertEquals(HttpStatus.CONFLICT, stripped.status, "constraints dropped at save no longer match the preview");
        var missing = assertThrows(DomainException.class, () -> svc.revalidateOrderedLocations(USER, WEDNESDAY, "09:00", "12:30",
            "s", null, List.of("s", "a", "c"), r.fingerprint(), List.of("d"), List.of("b")));
        assertEquals(HttpStatus.BAD_REQUEST, missing.status);
        var excludedInOrder = assertThrows(DomainException.class, () -> svc.revalidateOrderedLocations(USER, WEDNESDAY, "09:00", "12:30",
            "s", null, List.of("s", "b", "d"), r.fingerprint(), List.of("d"), List.of("b")));
        assertEquals(HttpStatus.BAD_REQUEST, excludedInOrder.status);
    }
}
