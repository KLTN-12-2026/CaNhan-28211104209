package com.carrental.modules.ai.itinerary;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.carrental.modules.ai.itinerary.ItinerarySearchTest.*;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.ai.itinerary.service.ItineraryPreviewService;
import com.carrental.modules.ai.routing.OsrmRoutingClient;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.branch.entity.Branch;
import com.carrental.modules.branch.repository.BranchRepository;
import com.carrental.modules.location.service.LocationService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ItineraryBranchTest {
    // Branch deliberately has the same ID as location a, but different coordinates. C-ITIN-AREA: about 15 km from the
    // places (16.100x, 108.200x), inside the branch's 30 km area, so the existing assertions keep their meaning.
    static final BranchService.Coordinates BRANCH = new BranchService.Coordinates("a", "Chi nhánh 7", "ACTIVE",
        new BigDecimal("16.2"), new BigDecimal("108.3"), 0);

    Facts facts() {
        var f = complete(List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)), 600);
        f.byPoint.put("16.2,108.3", "BRANCH");
        f.leg("BRANCH", "s", 2000, 900);
        for (String id : f.views.keySet()) f.leg(id, "BRANCH", 3000, 1200);
        return f;
    }

    ItineraryPreviewService service(Facts f, BranchService branches) {
        var locations = mock(LocationService.class);
        var routing = mock(OsrmRoutingClient.class);
        when(locations.activeCatalog(USER)).thenReturn(List.copyOf(f.views.values()));
        when(routing.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(a -> f.route(a.getArgument(0)));
        return new ItineraryPreviewService(locations, routing, CLOCK, branches);
    }

    ItineraryPreviewResponse preview(Facts f, boolean back, String end) {
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("a")).thenReturn(BRANCH);
        return service(f, branches).preview(USER, request("a", back, end));
    }

    ItineraryPreviewRequest request(String branch, boolean back, String end) {
        return new ItineraryPreviewRequest(LocalDate.parse("2027-02-10"), "08:00", end, "s", null, branch, back);
    }

    @Test void outboundOnlyKeepsOldLegMeaningAndIncludesBranchInNewTotals() {
        var f = facts();
        var r = preview(f, false, "12:00");
        assertEquals(Status.VALIDATED, r.status());
        assertEquals("08:15", r.items().getFirst().arrival());
        assertEquals(20, r.totals().totalTravelMinutes());
        assertEquals(2000, r.totals().totalDistanceMeters());
        assertNull(r.items().getLast().travelToNextMinutes());
        assertEquals(35, r.branchJourney().totalTravelMinutes());
        assertEquals(4, r.branchJourney().totalDistanceKm());
        assertEquals("10:05", r.branchJourney().finishTime());
        assertEquals("Chi nhánh 7", r.branchJourney().outbound().branchName());
        assertNull(r.branchJourney().inbound());
        assertTrue(r.fingerprint().startsWith("preview-branch:"));
        assertEquals(1, f.pairCalls("BRANCH", "s"));
        assertNull(r.withExplanation(null).branchJourney().inbound());
    }

    @Test void roundTripIncludesReturnAndTypedCacheCannotCollide() {
        var f = facts();
        var r = preview(f, true, "12:00");
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(55, r.branchJourney().totalTravelMinutes());
        assertEquals(7, r.branchJourney().totalDistanceKm());
        assertEquals("10:25", r.branchJourney().finishTime());
        assertEquals(20, r.branchJourney().inbound().travelMinutes());
        assertEquals(1, f.pairCalls("a", "BRANCH"));
        assertEquals(1, f.pairCalls("b", "a"));
        assertEquals(1, f.pairCalls("b", "BRANCH"));
        assertNotNull(r.withSuggestions(List.of()).branchJourney());
        assertNotNull(r.withPlanContext(r.planSource(), r.candidateSet()).branchJourney());
    }

    @Test void fingerprintSeparatesReturnChoiceBranchFactsAndLegFigures() {
        var f = facts();
        var outbound = preview(f, false, "12:00");
        var returning = preview(f, true, "12:00");
        assertNotEquals(outbound.fingerprint(), returning.fingerprint());
        for (String id : f.views.keySet()) f.leg(id, "BRANCH", 3500, 1200);
        assertNotEquals(returning.fingerprint(), preview(f, true, "12:00").fingerprint());
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("a")).thenReturn(new BranchService.Coordinates("a", "Chi nhánh mới",
            "ACTIVE", BRANCH.latitude(), BRANCH.longitude(), 1));
        assertNotEquals(outbound.fingerprint(), service(f, branches).preview(USER, request("a", false, "12:00")).fingerprint());
    }

    @Test void oldRequestHasNoBranchLookupsOrBranchTotals() {
        var branches = mock(BranchService.class);
        var r = service(facts(), branches).preview(USER, request(null, false, "12:00"));
        assertEquals(Status.VALIDATED, r.status());
        assertEquals("08:00", r.items().getFirst().arrival());
        assertEquals(20, r.totals().totalTravelMinutes());
        assertNull(r.branchJourney());
        verifyNoInteractions(branches);
    }

    @Test void returnWithoutBranchIsBadRequest() {
        var error = assertThrows(DomainException.class,
            () -> service(facts(), mock(BranchService.class)).preview(USER, request(null, true, "12:00")));
        assertEquals(HttpStatus.BAD_REQUEST, error.status);
        assertTrue(error.getMessage().contains("chi nhánh"));
    }

    @Test void missingInactiveAndUnlocatedBranchAreBadRequestsThroughPublicService() {
        var repository = mock(BranchRepository.class);
        var branches = new BranchService(repository, null, null, null);
        var s = service(facts(), branches);
        when(repository.findById("s")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(DomainException.class,
            () -> s.preview(USER, request("s", false, "12:00"))).status);
        var b = new Branch(); b.id = "s"; b.status = "INACTIVE";
        when(repository.findById("s")).thenReturn(Optional.of(b));
        assertEquals("Chi nhánh xuất phát không hoạt động.", assertThrows(DomainException.class,
            () -> s.preview(USER, request("s", false, "12:00"))).getMessage());
        b.status = "ACTIVE";
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(DomainException.class,
            () -> s.preview(USER, request("s", false, "12:00"))).status);
    }

    @Test void noRouteAndUnavailableAreDistinctForBothBranchLegs() {
        for (boolean inbound : List.of(false, true)) {
            var f = facts();
            if (inbound) for (String id : f.views.keySet()) f.legs.remove(id + "->BRANCH");
            else f.legs.remove("BRANCH->s");
            assertEquals(Status.NO_FEASIBLE_PLAN, preview(f, true, "12:00").status());
            var branches = mock(BranchService.class);
            when(branches.activeCoordinates("a")).thenReturn(BRANCH);
            var routing = mock(OsrmRoutingClient.class);
            when(routing.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(a -> {
                List<OsrmRoutingClient.Point> points = a.getArgument(0);
                if (points.get(inbound ? 1 : 0).latitude() == 16.2)
                    return new OsrmRoutingClient.Estimate(OsrmRoutingClient.Status.UNAVAILABLE, null, null, null);
                return f.route(points);
            });
            var locations = mock(LocationService.class);
            when(locations.activeCatalog(USER)).thenReturn(List.copyOf(f.views.values()));
            assertEquals(Status.UNAVAILABLE, new ItineraryPreviewService(locations, routing, CLOCK, branches)
                .preview(USER, request("a", true, "12:00")).status());
        }
    }

    @Test void outboundNoRouteSaysTheBranchIsOutsideTheRegionWithoutSuggestions() {
        var f = facts();
        f.legs.remove("BRANCH->s");
        var response = preview(f, true, "12:00");
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertEquals(List.of("s"), response.orderedLocationIds());
        assertEquals(List.of("Không có đường lái xe từ trạm Chi nhánh 7 tới " + f.views.get("s").name()
            + ": trạm nằm ngoài vùng có dữ liệu tham quan hiện tại. Hãy chọn trạm gần các điểm tham quan hoặc bỏ chọn trạm."),
            response.notices());
        assertTrue(response.suggestions().isEmpty(), "no alternative window can reach the start either");
        assertNull(response.planSource());
        assertNull(response.branchJourney());
    }

    @Test void returnNoRouteKeepsTheSearchedResultAndItsReturnNotice() {
        var f = facts();
        for (String id : f.views.keySet()) f.legs.remove(id + "->BRANCH");
        var response = preview(f, true, "12:00");
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertTrue(response.notices().stream().noneMatch(n -> n.startsWith("Không có đường lái xe từ trạm")),
            "the outbound leg exists, so the branch is not reported outside the region");
    }

    @Test void failedReturnDoesNotPruneFeasibleExtensionAndAlternativeWins() {
        var f = facts();
        f.leg("a", "BRANCH", 1000, 10000);
        f.leg("b", "BRANCH", 1000, 60);
        var r = preview(f, true, "10:10");
        assertEquals(Status.VALIDATED, r.status());
        assertEquals(List.of("s", "a", "b"), r.orderedLocationIds());
        assertEquals("10:06", r.branchJourney().finishTime());
        f.legs.remove("a->BRANCH");
        assertEquals(List.of("s", "a", "b"), preview(f, true, "10:10").orderedLocationIds());
    }

    @Test void lateReturnAndMidnightCannotWrapIntoFeasiblePlan() {
        var f = facts();
        for (String id : f.views.keySet()) f.leg(id, "BRANCH", 1000, 86400);
        assertEquals(Status.NO_FEASIBLE_PLAN, preview(f, true, "23:59").status());
        assertEquals(Status.VALIDATED, preview(f, false, "12:00").status());
        f.leg("BRANCH", "s", 1000, 86400);
        assertEquals(Status.NO_FEASIBLE_PLAN, preview(f, false, "23:59").status());
    }

    /** Independent exhaustive oracle: no production scheduler or prefix pruning; all stops open, 30min each. */
    @Test void searchMatchesBruteForceAcrossDirectedSmallGraphs() {
        var random = new Random(20261204);
        var orders = List.of(List.of("s", "a"), List.of("s", "b"),
            List.of("s", "a", "b"), List.of("s", "b", "a"));
        for (int sample = 0; sample < 40; sample++) {
            var f = facts();
            for (String from : List.of("s", "a", "b")) {
                for (String to : List.of("a", "b", "BRANCH")) {
                    if (from.equals(to)) continue;
                    if (random.nextInt(4) == 0) f.legs.remove(from + "->" + to);
                    else f.leg(from, to, 1000, random.nextInt(100) * 60 + 1);
                }
            }
            final int budget = 150;
            List<String> best = null;
            int bestTravel = Integer.MAX_VALUE;
            for (var order : orders) {
                int travel = 15;
                boolean routed = true;
                for (int i = 0; i < order.size(); i++) {
                    String to = i + 1 < order.size() ? order.get(i + 1) : "BRANCH";
                    var leg = f.legs.get(order.get(i) + "->" + to);
                    if (leg == null) { routed = false; break; }
                    travel += (int) Math.ceil(leg[1] / 60);
                }
                if (!routed || travel + 30 * order.size() > budget) continue;
                if (best == null || order.size() > best.size()
                        || (order.size() == best.size() && (travel < bestTravel
                        || (travel == bestTravel && String.join(",", order).compareTo(String.join(",", best)) < 0)))) {
                    best = order; bestTravel = travel;
                }
            }
            var actual = preview(f, true, "10:30");
            assertEquals(best == null ? Status.NO_FEASIBLE_PLAN : Status.VALIDATED, actual.status(), "sample " + sample);
            if (best != null) {
                assertEquals(best, actual.orderedLocationIds(), "sample " + sample);
                assertEquals(bestTravel, actual.branchJourney().totalTravelMinutes());
            }
        }
    }

    // ---- C-ITIN-AREA (14/12/2026): with a start branch, the plan stays in the branch's 30 km area ----

    /** A place like {@code open(id)} but at the given coordinates. */
    static com.carrental.modules.location.service.LocationService.PublicView at(String id, String lat, String lon) {
        var o = open(id, "x", 9);
        return new com.carrental.modules.location.service.LocationService.PublicView(id, "x", "x", "Điểm " + id,
            new BigDecimal(lat), new BigDecimal(lon), o.metadata());
    }

    /** facts() plus a place about 44 km north of the branch, with short legs to everything so only the area keeps it out. */
    Facts withFarPlace() {
        var f = facts();
        f.add(at("z", "16.6", "108.3"));
        for (String id : List.of("s", "a", "b")) { f.leg(id, "z", 100, 30); f.leg("z", id, 100, 30); }
        f.leg("BRANCH", "z", 100, 30);
        f.leg("z", "BRANCH", 100, 30);
        return f;
    }

    @Test void aStartOutsideTheBranchAreaIsRefusedBeforeAnyRouting() {
        var f = withFarPlace();
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("a")).thenReturn(BRANCH);
        var error = assertThrows(DomainException.class, () -> service(f, branches).preview(USER,
            new ItineraryPreviewRequest(LocalDate.parse("2027-02-10"), "08:00", "12:00", "z", null, "a", true)));
        assertEquals(HttpStatus.BAD_REQUEST, error.status);
        assertTrue(error.getMessage().contains("ngoài khu vực tham quan của Chi nhánh 7"), error.getMessage());
        assertTrue(error.getMessage().contains("30 km"));
        assertTrue(f.calls.isEmpty(), "no routing call");
    }

    @Test void placesOutsideTheAreaNeverEnterThePlanItsCandidatesOrItsSuggestions() {
        var f = withFarPlace();
        var r = preview(f, true, "12:00");
        assertEquals(Status.VALIDATED, r.status());
        assertFalse(r.orderedLocationIds().contains("z"));
        assertFalse(r.candidateSet().candidateIds().contains("z"), "the candidate set is the area's");
        assertTrue(f.calls.stream().noneMatch(c -> c.contains("z")), "the far place is never routed");
        // A window too short for any plan: the suggestions are searched inside the area too.
        var g = withFarPlace();
        var none = preview(g, true, "08:20");
        assertNotEquals(Status.VALIDATED, none.status());
        assertFalse(none.suggestions().isEmpty(), "suggestions were searched");
        assertTrue(none.suggestions().stream().noneMatch(s -> "z".equals(s.startLocationId())));
        assertTrue(g.calls.stream().noneMatch(c -> c.contains("z")));
    }

    @Test void withoutABranchTheWholeCatalogIsUsedAsBefore() {
        var f = withFarPlace();
        var r = service(f, mock(BranchService.class)).preview(USER,
            new ItineraryPreviewRequest(LocalDate.parse("2027-02-10"), "08:00", "12:00", "z", null, null, false));
        assertEquals(Status.VALIDATED, r.status(), "a far start is fine without a branch");
        assertEquals("z", r.orderedLocationIds().getFirst());
    }

    @Test void theAreaIsThirtyKilometresInAStraightLineAndNeedsCoordinates() {
        // 1 degree of latitude is about 111.195 km: 0.2689 deg ~ 29.9 km, 0.2707 deg ~ 30.1 km north of the branch.
        assertTrue(com.carrental.modules.ai.itinerary.service.BranchArea.contains(BRANCH, at("in", "16.4689", "108.3")));
        assertFalse(com.carrental.modules.ai.itinerary.service.BranchArea.contains(BRANCH, at("out", "16.4707", "108.3")));
        var noPoint = new com.carrental.modules.location.service.LocationService.PublicView("np", "x", "x", "Thiếu", null, null, null);
        assertFalse(com.carrental.modules.ai.itinerary.service.BranchArea.contains(BRANCH, noPoint));
        var near = com.carrental.modules.ai.itinerary.service.BranchArea.nearestFirst(BRANCH,
            List.of(at("far", "16.4", "108.3"), noPoint, at("b2", "16.25", "108.3"), at("b1", "16.25", "108.3")));
        assertEquals(List.of("b1", "b2", "far"), near.stream().map(v -> v.id()).toList(), "nearest first, ties by id");
    }
}
