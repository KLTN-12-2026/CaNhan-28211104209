package com.carrental.modules.ai.itinerary;

import static com.carrental.modules.ai.itinerary.ItinerarySearchTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.ai.itinerary.service.ItineraryChatPlanner;
import com.carrental.modules.ai.itinerary.service.ItineraryChatPlanner.Kind;
import com.carrental.modules.ai.itinerary.service.ItineraryPreviewService;
import com.carrental.modules.ai.routing.OsrmRoutingClient;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.modules.location.service.VisitMetadata;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/**
 * C-ITIN-CHAT: the chat planner picks start places nearest the branch (straight line, then id), tries at most three,
 * prefers a start the preview itself verified, stops on unavailable routing, errors or a spent budget, and lets the
 * real preview (with a routing double) do every check. Nothing here calls a model or saves an itinerary.
 */
class ItineraryChatPlannerTest {
    static final LocalDate WEDNESDAY = LocalDate.parse("2027-02-10");
    static final LocalTime EIGHT = LocalTime.of(8, 0), FIVE_PM = LocalTime.of(17, 0);

    static BranchService branchAt(String lat, String lon) {
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("dn")).thenReturn(new BranchService.Coordinates("dn", "KDrive Đà Nẵng", "ACTIVE",
            new BigDecimal(lat), new BigDecimal(lon), 1));
        return branches;
    }

    static AiRequestDeadline deadline() { return AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT); }

    // ---- With the real preview and a routing double ----

    record Real(ItineraryChatPlanner planner, Facts facts) {}

    Real real(List<PublicView> views, String branchLat, String branchLon) {
        var facts = complete(views, 600);
        facts.byPoint.put(Double.parseDouble(branchLat) + "," + Double.parseDouble(branchLon), "BRANCH");
        for (var v : views) { facts.leg("BRANCH", v.id(), 2000, 900); facts.leg(v.id(), "BRANCH", 2000, 900); }
        var locations = mock(LocationService.class);
        when(locations.activeCatalog(USER)).thenAnswer(a -> List.copyOf(facts.views.values()));
        var routing = mock(OsrmRoutingClient.class);
        when(routing.route(anyList(), any(AiRequestDeadline.class))).thenAnswer(a -> facts.route(a.getArgument(0)));
        var branches = branchAt(branchLat, branchLon);
        var preview = new ItineraryPreviewService(locations, routing, CLOCK, branches);
        return new Real(new ItineraryChatPlanner(preview, locations, branches), facts);
    }

    @Test void nearestUsablePlaceStartsARoundTripFromTheBranchWithBranchLegsInTheTotals() {
        // Points are 16.100n,108.200n; the branch sits just beside c, so c is the nearest start.
        var r = real(List.of(open("a", "x", 1), open("b", "x", 2), open("c", "x", 3)), "16.10031", "108.20031");
        var out = r.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.VALIDATED, out.kind());
        assertEquals(1, out.tries());
        assertEquals("KDrive Đà Nẵng", out.branchName());
        var plan = out.plan();
        assertEquals("c", plan.items().getFirst().locationId());
        assertEquals(3, plan.items().size());
        assertNotNull(plan.branchJourney().outbound());
        assertNotNull(plan.branchJourney().inbound(), "the chat plan returns to the branch");
        assertEquals(15, plan.branchJourney().outbound().travelMinutes());
        assertTrue(plan.branchJourney().totalTravelMinutes() > plan.totals().totalTravelMinutes(),
            "journey totals include the two branch legs");
        assertNull(plan.explanation(), "no Gemini explanation in the chat path");
    }

    @Test void placesWithoutDurationOrClosedThatDayAreNeverStarts() {
        var ev = new VisitMetadata.Evidence("https://example.invalid/x", Instant.parse("2027-01-01T00:00:00Z"));
        var closedWednesday = new VisitMetadata("Asia/Ho_Chi_Minh",
            Map.of(DayOfWeek.WEDNESDAY, new VisitMetadata.Hours(VisitMetadata.State.CLOSED, List.of())), Map.of(), 30, ev, ev);
        var noDuration = new VisitMetadata("Asia/Ho_Chi_Minh",
            Map.of(DayOfWeek.WEDNESDAY, new VisitMetadata.Hours(VisitMetadata.State.OPEN_24H, List.of())), Map.of(), null, ev, null);
        // The two places nearest the branch cannot start a plan; the third can.
        var views = List.of(
            new PublicView("near1", "x", "x", "Đóng thứ Tư", new BigDecimal("16.1003"), new BigDecimal("108.2003"), closedWednesday),
            new PublicView("near2", "x", "x", "Thiếu thời lượng", new BigDecimal("16.1002"), new BigDecimal("108.2002"), noDuration),
            open("far", "x", 9), open("far2", "x", 8));
        var r = real(views, "16.10031", "108.20031");
        var out = r.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.VALIDATED, out.kind());
        assertEquals("far2", out.plan().items().getFirst().locationId());
    }

    @Test void noPlaceWithHoursAndDurationThatDayIsNoCandidateWithoutAnyRoutingCall() {
        var r = real(List.of(open("a", "x", 1), open("b", "x", 2)), "16.10011", "108.20011");
        var thursday = WEDNESDAY.plusDays(1); // open() only knows Wednesday hours
        var out = r.planner().suggest(USER, "dn", thursday, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.NO_CANDIDATE, out.kind());
        assertEquals(0, out.tries());
        assertTrue(r.facts().calls.isEmpty());
    }

    @Test void placesOnlyOutsideTheBranchAreaAreNoCandidateNotAServiceErrorAndNeverRouted() {
        // C-ITIN-AREA: the places sit at 16.100x,108.200x; a branch 0.5 deg north (~55 km) has none in its 30 km area.
        var r = real(List.of(open("a", "x", 1), open("b", "x", 2)), "16.6", "108.2");
        var out = r.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.NO_CANDIDATE, out.kind());
        assertEquals(0, out.tries());
        assertNull(out.reason());
        assertTrue(r.facts().calls.isEmpty());
        // With places on both sides of the 30 km line, the one outside (~33 km) is never part of the plan.
        var mixed = real(List.of(open("a", "x", 1), open("b", "x", 2), ItineraryBranchTest.at("far", "16.5", "108.2")), "16.2", "108.2");
        var plan = mixed.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.VALIDATED, plan.kind());
        assertFalse(plan.plan().orderedLocationIds().contains("far"));
    }

    @Test void routingDownIsUnavailableAfterOneTryNotNoPlan() {
        var r = real(List.of(open("a", "x", 1), open("b", "x", 2), open("c", "x", 3)), "16.10011", "108.20011");
        r.facts().unavailableAfterCalls = 0;
        var out = r.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.UNAVAILABLE, out.kind());
        assertEquals(1, out.tries());
        assertEquals(ItineraryChatPlanner.ROUTING, out.reason());
    }

    @Test void overnightOpeningHoursCountForTheTripDay() {
        var ev = new VisitMetadata.Evidence("https://example.invalid/x", Instant.parse("2027-01-01T00:00:00Z"));
        // Opens Tuesday 20:00 until Wednesday 02:00 and has no Wednesday hours of its own: on Wednesday only the
        // 00:00-02:00 carried over from Tuesday makes them usable. They are the only places, so losing that would be NO_CANDIDATE.
        var overnight = new VisitMetadata("Asia/Ho_Chi_Minh", Map.of(DayOfWeek.TUESDAY, new VisitMetadata.Hours(VisitMetadata.State.INTERVALS,
            List.of(new VisitMetadata.Interval("20:00", "02:00", true)))), Map.of(), 30, ev, ev);
        var view = new PublicView("night", "x", "x", "Chợ đêm", new BigDecimal("16.1001"), new BigDecimal("108.2001"), overnight);
        var market = new PublicView("night2", "x", "x", "Phố đêm", new BigDecimal("16.1002"), new BigDecimal("108.2002"), overnight);
        var r = real(List.of(view, market), "16.10011", "108.20011");
        var out = r.planner().suggest(USER, "dn", WEDNESDAY, LocalTime.of(0, 0), LocalTime.of(2, 0), deadline());
        assertEquals(Kind.VALIDATED, out.kind(), String.valueOf(out.plan() == null ? out.reason() : out.plan().notices()));
        assertEquals("night", out.plan().items().getFirst().locationId());
        assertEquals(Kind.NO_CANDIDATE, r.planner().suggest(USER, "dn", WEDNESDAY.plusDays(1), EIGHT, FIVE_PM, deadline()).kind(),
            "Thursday has nothing carried over");
    }

    // ---- Trial order and stops, with a preview double ----

    record Doubled(ItineraryChatPlanner planner, ItineraryPreviewService preview) {}

    Doubled doubled(List<PublicView> views) {
        var preview = mock(ItineraryPreviewService.class);
        when(preview.effectiveIntervals(any(), any())).thenReturn(List.of(new ItineraryPreviewService.EffectiveInterval(0, 1440)));
        var locations = mock(LocationService.class);
        when(locations.activeCatalog(USER)).thenReturn(views);
        return new Doubled(new ItineraryChatPlanner(preview, locations, branchAt("16.1001", "108.2001")), preview);
    }

    static ItineraryPreviewResponse noPlan(ItineraryPreviewResponse.Suggestion... suggestions) {
        return new ItineraryPreviewResponse(Status.NO_FEASIBLE_PLAN, null, List.of(), List.of(), null, null, List.of("x"))
            .withSuggestions(List.of(suggestions));
    }

    static ItineraryPreviewResponse status(Status status) {
        return new ItineraryPreviewResponse(status, null, List.of(), List.of(), null, null, List.of("routing"));
    }

    List<String> startsTried(ItineraryPreviewService preview, int times) {
        var captor = ArgumentCaptor.forClass(ItineraryPreviewRequest.class);
        verify(preview, times(times)).preview(eq(USER), captor.capture(), any(AiRequestDeadline.class));
        var out = new ArrayList<String>();
        for (var r : captor.getAllValues()) {
            assertEquals("dn", r.startBranchId());
            assertTrue(r.returnToBranch());
            assertEquals("08:00", r.startTime());
            assertEquals("17:00", r.endTime());
            assertNull(r.preferredCategoryId());
            out.add(r.startLocationId());
        }
        return out;
    }

    @Test void aStartThePreviewVerifiedForTheSameWindowIsTriedBeforeTheNextNearest() {
        var d = doubled(List.of(open("a", "x", 1), open("b", "x", 2), open("c", "x", 3)));
        var verified = new ItineraryPreviewResponse.Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "08:00", "17:00", "c", "Điểm c", 2);
        var laterEnd = new ItineraryPreviewResponse.Suggestion(ItineraryPreviewResponse.SUGGEST_LATER_END, "08:00", "18:00", "a", "Điểm a", 2);
        when(d.preview().preview(eq(USER), argThat(r -> r != null && "a".equals(r.startLocationId())), any())).thenReturn(noPlan(laterEnd, verified));
        when(d.preview().preview(eq(USER), argThat(r -> r != null && "c".equals(r.startLocationId())), any())).thenReturn(status(Status.VALIDATED));
        var out = d.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.VALIDATED, out.kind());
        assertEquals(List.of("a", "c"), startsTried(d.preview(), 2));
    }

    @Test void atMostThreeStartsAreTriedNearestFirstThenNotFoundKeepsTheLastAnswer() {
        var d = doubled(List.of(open("d", "x", 4), open("c", "x", 3), open("b", "x", 2), open("a", "x", 1)));
        var other = new ItineraryPreviewResponse.Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "09:00", "17:00", "d", "Điểm d", 2);
        when(d.preview().preview(eq(USER), any(), any())).thenReturn(noPlan(other)); // a start for another window is not taken
        var out = d.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.NOT_FOUND, out.kind());
        assertEquals(ItineraryChatPlanner.MAX_TRIES, out.tries());
        assertEquals(List.of("a", "b", "c"), startsTried(d.preview(), 3));
        assertEquals(Status.NO_FEASIBLE_PLAN, out.plan().status());
    }

    @Test void unavailableRoutingStopsTheSearchAtOnce() {
        var d = doubled(List.of(open("a", "x", 1), open("b", "x", 2)));
        when(d.preview().preview(eq(USER), any(), any())).thenReturn(status(Status.UNAVAILABLE));
        var out = d.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.UNAVAILABLE, out.kind());
        assertEquals(List.of("a"), startsTried(d.preview(), 1));
    }

    @Test void aRefusalFromThePreviewStopsWithoutRetrying() {
        for (var error : List.of(new DomainException(HttpStatus.TOO_MANY_REQUESTS, "Quá nhiều yêu cầu."),
                DomainException.bad("Giờ bắt đầu trong ngày hôm nay phải ở tương lai."))) {
            var d = doubled(List.of(open("a", "x", 1), open("b", "x", 2)));
            when(d.preview().preview(eq(USER), any(), any())).thenThrow(error);
            var out = d.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
            assertEquals(Kind.UNAVAILABLE, out.kind(), error.getMessage());
            assertEquals(error.getMessage(), out.reason());
            assertEquals(List.of("a"), startsTried(d.preview(), 1));
        }
    }

    @Test void aSpentBudgetCallsNoPreview() {
        var d = doubled(List.of(open("a", "x", 1)));
        var spent = AiRequestDeadline.start(Duration.ofSeconds(1), AiRequestDeadline.Operation.CHAT);
        var out = d.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, spent);
        assertEquals(Kind.UNAVAILABLE, out.kind());
        assertEquals("BUDGET", out.reason());
        verify(d.preview(), never()).preview(any(), any(), any());
    }

    @Test void theSameDeadlineIsPassedToEveryTry() {
        var d = doubled(List.of(open("a", "x", 1), open("b", "x", 2)));
        when(d.preview().preview(eq(USER), any(), any())).thenReturn(noPlan());
        var shared = deadline();
        d.planner().suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, shared);
        verify(d.preview(), times(2)).preview(eq(USER), any(), same(shared));
    }

    @Test void anInactiveOrUnlocatedBranchIsUnavailableWithItsReason() {
        var preview = mock(ItineraryPreviewService.class);
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("dn")).thenThrow(DomainException.bad("Chi nhánh xuất phát chưa có tọa độ được xác nhận."));
        var out = new ItineraryChatPlanner(preview, mock(LocationService.class), branches)
            .suggest(USER, "dn", WEDNESDAY, EIGHT, FIVE_PM, deadline());
        assertEquals(Kind.UNAVAILABLE, out.kind());
        assertTrue(out.reason().contains("tọa độ"));
        verifyNoInteractions(preview);
    }

    @Test void thePlannerHasNoStorageDependency() {
        for (var c : ItineraryChatPlanner.class.getDeclaredConstructors())
            for (var p : c.getParameterTypes())
                assertFalse(p.getSimpleName().contains("Storage") || p.getSimpleName().contains("Repository"), p.getName());
    }

    // ---- C-ITIN-CHAT2: reference list near a branch ----

    @Test void nearbyListsAtMostFiveActivePlacesWithin30KmNearestFirstWithoutRouting() {
        var ev = new VisitMetadata.Evidence("https://example.invalid/x", Instant.parse("2027-01-01T00:00:00Z"));
        var noDuration = new VisitMetadata("Asia/Ho_Chi_Minh", Map.of(), Map.of(), null, ev, null);
        var views = new ArrayList<PublicView>();
        for (int i = 1; i <= 6; i++) views.add(new PublicView("p" + i, "x", "Bảo tàng", "Điểm " + i,
            new BigDecimal("16.1" + i), new BigDecimal("108.2"), i == 2 ? noDuration : null));
        views.add(new PublicView("tie", "x", "Chợ", "Điểm hòa", new BigDecimal("16.11"), new BigDecimal("108.2"), null));
        views.add(new PublicView("far", "x", "Bảo tàng", "Xa", new BigDecimal("16.50"), new BigDecimal("108.2"), null));
        views.add(new PublicView("nopoint", "x", "Bảo tàng", "Thiếu tọa độ", null, null, null));
        var locations = mock(LocationService.class);
        when(locations.activeCatalog(USER)).thenReturn(views);
        var routing = mock(OsrmRoutingClient.class);
        var planner = new ItineraryChatPlanner(new ItineraryPreviewService(locations, routing, CLOCK), locations, branchAt("16.10", "108.2"));
        var near = planner.nearby(USER, "dn");
        assertEquals(List.of("p1", "tie", "p2", "p3", "p4"), near.stream().map(ItineraryChatPlanner.Place::id).toList(),
            "nearest first, ties by id, places without hours or duration included, at most five");
        assertEquals(1.1, near.get(0).km(), 0.05);
        assertTrue(near.stream().allMatch(p -> p.km() <= ItineraryChatPlanner.NEARBY_KM));
        verifyNoInteractions(routing);
        var branches = mock(BranchService.class);
        when(branches.activeCoordinates("dn")).thenThrow(DomainException.bad("Chi nhánh xuất phát chưa có tọa độ được xác nhận."));
        assertNull(new ItineraryChatPlanner(mock(ItineraryPreviewService.class), locations, branches).nearby(USER, "dn"));
    }
}
