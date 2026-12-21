package com.carrental.modules.ai.itinerary;

import static com.carrental.modules.ai.itinerary.ItineraryLunchBreakTest.*;
import static com.carrental.modules.ai.itinerary.ItinerarySearchTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.ai.itinerary.service.ItineraryPreviewService;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.modules.location.service.VisitMetadata;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * ITIN-Q-3B (approved 17/12/2026): the customer may leave the start empty. At most three starts are tried and the best
 * plan by the usual ranking is kept. With a branch the three places nearest to it are tried; without one, the places
 * with most other usable places within 30 km, then nearest to the first must-visit place, then by ID. Places from
 * {@link ItineraryLunchBreakTest#place} with number n lie at (16.1000+n/10000, 108.2000+n/10000): a higher n is nearer
 * the test branch at (16.2, 108.3); n = 4000 lies about 60 km from the others. Expected plans are worked out by hand.
 */
class ItineraryAutoStartTest {

    static ItineraryPreviewResponse auto(ItineraryPreviewService service, String start, String end, String branch,
            List<String> must, List<String> excluded) {
        return service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, start, end, null, null, branch, false, false,
            must, excluded));
    }

    static ItineraryPreviewResponse given(ItineraryPreviewService service, String startId, String start, String end,
            String branch) {
        return service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, start, end, startId, null, branch, false,
            false, null, null));
    }

    static ItineraryPreviewService plain(Facts facts) {
        return service(facts, mock(LocationService.class));
    }

    /** Branch at (16.2, 108.3) with a 10-minute drive to every place. */
    static ItineraryPreviewService branch(Facts facts) {
        var service = withBranch(facts);
        for (String id : facts.views.keySet()) facts.leg("BRANCH", id, 2000, 600);
        return service;
    }

    /**
     * Tried e, d, c (nearest to the branch). Every drive from e or d takes 30 minutes, others 10. Window 08:00-12:00:
     * from e: e 08:10-09:10, a 09:40-10:40, b 10:50-11:50 (travel 10+30+10 = 50); from c: c 08:10-09:10,
     * a 09:20-10:20, b 10:30-11:30 (travel 30). Three stops each; c wins on travel although e, tried first, is valid.
     */
    @Test void withABranchTheThreeNearestAreTriedAndTheBestPlanWins() {
        var facts = hourVisits("a", "b", "c", "d", "e");
        for (String to : List.of("a", "b", "c", "d", "e")) {
            if (!to.equals("e")) facts.leg("e", to, 5000, 1800);
            if (!to.equals("d")) facts.leg("d", to, 5000, 1800);
        }
        var service = branch(facts);
        var fromE = given(service, "e", "08:00", "12:00", "br");
        assertEquals(Status.VALIDATED, fromE.status(), "the first start tried has a valid plan too");
        assertNull(fromE.criteria().autoStartTriedIds(), "a given start is not marked as chosen by the system");

        var r = auto(service, "08:00", "12:00", "br", null, null);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("c", "a", "b"), r.orderedLocationIds());
        assertEquals(List.of("08:10-09:10", "09:20-10:20", "10:30-11:30"), times(r));
        assertEquals("c", r.criteria().startLocationId());
        assertEquals("Điểm c", r.criteria().startLocationName());
        assertEquals(List.of("e", "d", "c"), r.criteria().autoStartTriedIds());
        assertEquals(given(service, "c", "08:00", "12:00", "br").fingerprint(), r.fingerprint());
    }

    /**
     * No branch: a (n = 4000) is 60 km from b-e, which each have three usable places within 30 km, so a is never tried
     * although its ID is smallest. a has no road either. Window 09:00-12:30 holds three stops; all three starts give
     * equal plans, so the smaller ID list b, c, d wins.
     */
    @Test void withoutABranchTheDensestClusterIsTriedAndAFarPlaceIsNot() {
        var facts = complete(List.of(place("a", 4000, 60, null, null), place("b", 1, 60, null, null),
            place("c", 2, 60, null, null), place("d", 3, 60, null, null), place("e", 4, 60, null, null)), 600);
        facts.legs.keySet().removeIf(k -> k.startsWith("a->") || k.endsWith("->a"));
        var r = auto(plain(facts), "09:00", "12:30", null, null, null);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("b", "c", "d"), r.criteria().autoStartTriedIds());
        assertEquals(List.of("b", "c", "d"), r.orderedLocationIds());
        assertEquals(given(plain(facts), "b", "09:00", "12:30", null).fingerprint(), r.fingerprint(),
            "saving re-checks the same plan from the chosen start");
    }

    /** Same cluster: e must be visited, so it is not tried; d, c, b follow by distance to e. b is left out instead. */
    @Test void mustVisitAndLeftOutPlacesAreNeverTried() {
        var facts = hourVisits("b", "c", "d", "e");
        var mustE = auto(plain(facts), "09:00", "12:30", null, List.of("e"), null);
        assertEquals(List.of("d", "c", "b"), mustE.criteria().autoStartTriedIds());
        assertTrue(mustE.orderedLocationIds().contains("e"), mustE.orderedLocationIds().toString());
        assertEquals(List.of("e"), mustE.criteria().mustVisitIds());

        var skipB = auto(plain(facts), "09:00", "12:30", null, null, List.of("b"));
        assertEquals(List.of("c", "d", "e"), skipB.criteria().autoStartTriedIds());
        assertFalse(skipB.orderedLocationIds().contains("b"));
    }

    @Test void aBlankStartIsAutomaticToo() {
        var facts = hourVisits("b", "c", "d");
        var r = plain(facts).preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "09:00", "12:30", " ", null));
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("b", "c", "d"), r.criteria().autoStartTriedIds());
    }

    /**
     * 09:00-09:30 cannot hold one 60-minute visit: every start fails. The answer names the three starts; the first
     * one's later end 11:30 holds b and c, and no start already tried is offered again.
     */
    @Test void noPlanNamesTheStartsTriedAndNeverOffersThemAgain() {
        var r = auto(plain(hourVisits("b", "c", "d", "e")), "09:00", "09:30", null, null, null);
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        assertEquals(List.of("b", "c", "d"), r.criteria().autoStartTriedIds());
        assertTrue(r.notices().get(0).contains("3 điểm đầu (Điểm b, Điểm c, Điểm d)"), r.notices().toString());
        assertTrue(r.suggestions().stream().anyMatch(s -> s.kind().equals(ItineraryPreviewResponse.SUGGEST_LATER_END)
            && "b".equals(s.startLocationId()) && "11:30".equals(s.endTime()) && s.locationCount() == 2),
            r.suggestions().toString());
        assertTrue(r.suggestions().stream().noneMatch(s -> List.of("c", "d").contains(s.startLocationId())),
            r.suggestions().toString());
    }

    @Test void nothingUsableToStartFromNeedsData() {
        var facts = complete(List.of(place("b", 1, 0, null, null), place("c", 2, 0, null, null)), 600);
        var r = auto(plain(facts), "09:00", "12:30", null, null, null);
        assertEquals(Status.NEEDS_DATA, r.status());
        assertTrue(r.notices().get(0).contains("để hệ thống chọn làm điểm đầu"), r.notices().toString());
        assertNull(r.criteria().startLocationId());
    }

    @Test void routingDownIsUnavailableAndNamesTheStartTried() {
        var facts = hourVisits("b", "c", "d");
        facts.unavailableAfterCalls = 0;
        var r = auto(plain(facts), "09:00", "12:30", null, null, null);
        assertEquals(Status.UNAVAILABLE, r.status());
        assertEquals(List.of("b"), r.criteria().autoStartTriedIds());
    }

    /** The e, d, c case above; e is tried first and has a valid plan, c (tried third) would be best. */
    static Facts slowFromEAndD() {
        var facts = hourVisits("a", "b", "c", "d", "e");
        for (String to : List.of("a", "b", "c", "d", "e")) {
            if (!to.equals("e")) facts.leg("e", to, 5000, 1800);
            if (!to.equals("d")) facts.leg("d", to, 5000, 1800);
        }
        return facts;
    }

    /** Route calls the first try (start e) makes, counted by planning from e as a given start on fresh facts. */
    static int callsOfFirstTry() {
        var facts = slowFromEAndD();
        var fromE = given(branch(facts), "e", "08:00", "12:00", "br");
        assertEquals(Status.VALIDATED, fromE.status());
        var all = slowFromEAndD();
        auto(branch(all), "08:00", "12:00", "br", null, null);
        assertTrue(all.calls.size() > facts.calls.size(), "the later tries make route calls of their own");
        assertEquals(facts.calls, all.calls.subList(0, facts.calls.size()), "the first try routes exactly as start e");
        return facts.calls.size();
    }

    /**
     * Review 17/12 (finding 1): the request budget runs out right after the first try. The plan from e is kept and
     * says only 1 of 3 starts was tried, instead of the spent budget throwing the plan away.
     */
    @Test void aBudgetSpentAfterAPlanKeepsThatPlanAndSaysSo() {
        int firstTry = callsOfFirstTry();
        var facts = slowFromEAndD();
        var service = branch(facts);
        var budget = Duration.ofSeconds(60);
        var deadline = AiRequestDeadline.withTicker(budget,
            () -> facts.calls.size() >= firstTry ? budget.toNanos() + 1 : 0L);
        var r = service.preview(USER, new ItineraryPreviewRequest(WEDNESDAY, "08:00", "12:00", null, null, "br", false,
            false, null, null), deadline);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals("e", r.criteria().startLocationId());
        assertEquals(List.of("e"), r.criteria().autoStartTriedIds());
        assertTrue(r.notices().stream().anyMatch(n -> n.contains("chỉ thử được 1/3 điểm đầu (hết thời gian xử lý)")),
            r.notices().toString());
    }

    /** Review 17/12 (finding 2, owner's choice): routing down after a plan keeps that plan and names the reason. */
    @Test void routingDownAfterAPlanKeepsThatPlanAndSaysSo() {
        int firstTry = callsOfFirstTry();
        var facts = slowFromEAndD();
        facts.unavailableAfterCalls = firstTry;
        var r = auto(branch(facts), "08:00", "12:00", "br", null, null);
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("e"), r.criteria().autoStartTriedIds());
        assertTrue(r.notices().stream().anyMatch(n -> n.contains("chỉ thử được 1/3 điểm đầu (dịch vụ định tuyến không trả lời)")),
            r.notices().toString());
    }

    @Test void everyStartTriedLeavesNoReducedTriesNotice() {
        var r = auto(branch(slowFromEAndD()), "08:00", "12:00", "br", null, null);
        assertEquals(List.of("e", "d", "c"), r.criteria().autoStartTriedIds());
        assertTrue(r.notices().stream().noneMatch(n -> n.contains("chỉ thử được")), r.notices().toString());
    }

    /** Review 17/12 (finding 4): every place is a must-visit or left out, so no start is left: no plan, not a data gap. */
    @Test void noStartLeftByTheCustomersChoicesIsNoPlan() {
        var r = auto(plain(hourVisits("b", "c", "d")), "09:00", "12:30", null, List.of("b", "c"), List.of("d"));
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        assertTrue(r.notices().get(0).contains("ngoài các điểm phải ghé và điểm bỏ qua"), r.notices().toString());
    }

    /** Review 17/12 (finding 4): places with full facts that are recorded closed that day are no plan, not a data gap. */
    @Test void placesKnownClosedThatDayAreNoPlan() {
        var ev = new VisitMetadata.Evidence("https://example.invalid/x", java.time.Instant.parse("2027-01-01T00:00:00Z"));
        var closed = new VisitMetadata("Asia/Ho_Chi_Minh",
            Map.of(DayOfWeek.WEDNESDAY, new VisitMetadata.Hours(VisitMetadata.State.CLOSED, List.of())), Map.of(), 60, ev, ev);
        var facts = complete(List.of(new PublicView("b", "x", "x", "Điểm b", new BigDecimal("16.1001"), new BigDecimal("108.2001"), closed),
            new PublicView("c", "x", "x", "Điểm c", new BigDecimal("16.1002"), new BigDecimal("108.2002"), closed)), 600);
        var r = auto(plain(facts), "09:00", "12:30", null, null, null);
        assertEquals(Status.NO_FEASIBLE_PLAN, r.status());
        assertTrue(r.notices().get(0).contains("đều đóng cửa vào ngày 2027-02-10"), r.notices().toString());
    }
}
