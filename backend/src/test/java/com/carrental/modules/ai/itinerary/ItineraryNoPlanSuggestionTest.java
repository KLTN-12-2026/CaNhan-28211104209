package com.carrental.modules.ai.itinerary;

import static com.carrental.modules.ai.itinerary.ItinerarySearchTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Suggestion;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.modules.location.service.VisitMetadata;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * RT-ITIN-NOPLAN: a NO_FEASIBLE_PLAN after the full search says why, place by place, and offers only changed time
 * windows or start locations for which the same search found a VALIDATED plan. Nothing is applied by the backend
 * and the main result (status, order, notices, fingerprint) is the same as without suggestions.
 */
class ItineraryNoPlanSuggestionTest {

    static ItineraryPreviewResponse preview(Facts facts, String date, String start, String end, String startId) {
        return service(facts, mock(LocationService.class))
            .preview(USER, new ItineraryPreviewRequest(LocalDate.parse(date), start, end, startId, null));
    }

    /** Open every day between the given hours, 30-minute visit. */
    static PublicView between(String id, String opens, String closes, int n) {
        var weekly = new EnumMap<DayOfWeek, VisitMetadata.Hours>(DayOfWeek.class);
        for (var day : DayOfWeek.values())
            weekly.put(day, new VisitMetadata.Hours(VisitMetadata.State.INTERVALS, List.of(new VisitMetadata.Interval(opens, closes, false))));
        var ev = new VisitMetadata.Evidence("https://example.invalid/" + id, Instant.parse("2027-01-01T00:00:00Z"));
        var meta = new VisitMetadata("Asia/Ho_Chi_Minh", weekly, Map.of(), 30, ev, ev).validated(CLOCK);
        return new PublicView(id, "x", "x", "Điểm " + id, new BigDecimal("16." + (1000 + n)), new BigDecimal("108." + (2000 + n)), meta);
    }

    static PublicView allDays(String id, int n) {
        return new PublicView(id, "x", "x", "Điểm " + id, new BigDecimal("16." + (1000 + n)), new BigDecimal("108." + (2000 + n)),
            weeklyAll(VisitMetadata.State.OPEN_24H));
    }

    @Test void laterEndIsSuggestedOnlyWhenTheSameSearchValidatesIt() {
        var facts = complete(List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)), 3600); // 60-min legs
        var response = run(facts, "09:00", null);

        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertEquals(List.of("s", "a"), response.orderedLocationIds(), "main result unchanged by the suggestion search");
        assertNull(response.fingerprint());
        assertEquals(List.of(new Suggestion(ItineraryPreviewResponse.SUGGEST_LATER_END, "08:00", "10:00", "s", "Điểm s", 2)),
            response.suggestions(), "s 08:00-08:30, 60-min leg, a 09:30-10:00 fits a 10:00 end; no other start fits 09:00");
        var calls = facts.calls;
        assertEquals(calls.size(), new HashSet<>(calls).size(), "suggestions reuse the request's leg cache");

        var applied = run(complete(List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)), 3600), "10:00", null);
        assertEquals(Status.VALIDATED, applied.status(), "resubmitting the suggestion gives the promised plan");
        assertEquals(2, applied.orderedLocationIds().size());
        assertTrue(applied.suggestions().isEmpty(), "no suggestion with a VALIDATED plan");
    }

    @Test void startThatDoesNotFitAloneIsNamedAsTheReason() {
        var facts = complete(List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)), 600);
        var response = run(facts, "08:20", null); // a 30-minute visit at the start already ends 08:30
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertEquals("Lý do: riêng điểm đầu 'Điểm s' đã không vừa khung giờ 08:00–08:20 (tham quan xong sau giờ kết thúc 08:20).",
            response.notices().get(response.notices().size() - 1));
        assertEquals(new Suggestion(ItineraryPreviewResponse.SUGGEST_LATER_END, "08:00", "09:20", "s", "Điểm s", 2),
            response.suggestions().get(0));
    }

    @Test void reasonsAreGroupedPerPlaceAndOtherStartsAreOffered() {
        var views = List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3));
        var facts = complete(views, 600);
        facts.legs.remove("s->a");
        facts.legs.remove("s->b"); // the start reaches nobody; a and b reach each other
        var response = run(facts, "12:00", null);

        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertEquals("Lý do với từng điểm sau điểm đầu 'Điểm s': không có tuyến lái xe từ điểm đầu: Điểm a, Điểm b.",
            response.notices().get(response.notices().size() - 1));
        assertEquals(List.of(
                new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "08:00", "12:00", "a", "Điểm a", 3),
                new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "08:00", "12:00", "b", "Điểm b", 3)),
            response.suggestions(), "no time change helps; from a or b the start is reached last (a->b->s, b->a->s)");
    }

    @Test void mixedReasonsKeepTheirOwnGroup() {
        var views = List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3));
        var facts = complete(views, 3600);
        facts.legs.remove("s->b");
        var response = run(facts, "09:00", null);
        assertEquals("Lý do với từng điểm sau điểm đầu 'Điểm s': tham quan xong sau giờ kết thúc 09:00: Điểm a; "
            + "không có tuyến lái xe từ điểm đầu: Điểm b.", response.notices().get(response.notices().size() - 1));
    }

    @Test void nothingIsSuggestedWhenNoAlternativeWorks() {
        var facts = new Facts();
        List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)).forEach(facts::add); // no leg anywhere
        var response = run(facts, "12:00", null);
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertTrue(response.suggestions().isEmpty(), response.suggestions().toString());
    }

    @Test void routingFailureDuringSuggestionsKeepsTheMainResult() {
        var facts = complete(List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)), 3600);
        var plain = run(complete(List.of(open("s", "x", 1), open("a", "x", 2), open("b", "x", 3)), 3600), "09:00", null);
        facts.unavailableAfterCalls = 2; // the main search needs s->a and s->b only; the next new leg fails
        var response = run(facts, "09:00", null);
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status(), "never UNAVAILABLE because of a suggestion");
        assertEquals(plain.notices(), response.notices());
        assertEquals(plain.orderedLocationIds(), response.orderedLocationIds());
        assertEquals(plain.planSource(), response.planSource());
        assertTrue(response.suggestions().isEmpty(), "an unverified alternative is never offered");
    }

    @Test void earlierStartIsNeverInThePastToday() {
        // CLOCK: 2027-02-01 07:00 in Vietnam. a closes at 08:00, so only an earlier start or a start at a fits.
        var views = List.of(allDays("s", 1), between("a", "06:00", "08:00", 2));
        var today = complete(views, 600);
        var response = preview(today, "2027-02-01", "07:30", "12:00", "s");
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertEquals("Lý do với từng điểm sau điểm đầu 'Điểm s': không còn khung giờ mở cửa đủ thời gian tham quan khi tới: Điểm a.",
            response.notices().get(response.notices().size() - 1));
        assertEquals(List.of(new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "07:30", "12:00", "a", "Điểm a", 2)),
            response.suggestions(), "06:30 and 05:30 are already past today");

        var later = preview(complete(views, 600), "2027-02-10", "07:30", "12:00", "s");
        assertEquals(List.of(
                new Suggestion(ItineraryPreviewResponse.SUGGEST_EARLIER_START, "06:30", "12:00", "s", "Điểm s", 2),
                new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "07:30", "12:00", "a", "Điểm a", 2)),
            later.suggestions(), "s 06:30-07:00, a 07:10-07:40 fits before 08:00");
    }

    /** First reading T0 (request start), every later reading T1: models a search that crosses a minute. */
    static final class StepClock extends Clock {
        final java.util.concurrent.atomic.AtomicInteger reads;
        final Instant t0, t1;
        final ZoneId zone;
        StepClock(Instant t0, Instant t1, java.util.concurrent.atomic.AtomicInteger reads, ZoneId zone) {
            this.t0 = t0; this.t1 = t1; this.reads = reads; this.zone = zone;
        }
        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId z) { return new StepClock(t0, t1, reads, z); }
        @Override public Instant instant() { return reads.getAndIncrement() == 0 ? t0 : t1; }
    }

    /** Codex review P2: a time that became past while the search ran is never suggested. */
    @Test void earlierStartIsCheckedAgainstTheClockWhenSuggested() {
        var views = List.of(allDays("s", 1), between("a", "06:00", "09:00", 2));
        var facts = complete(views, 600);
        var routing = mock(com.carrental.modules.ai.routing.OsrmRoutingClient.class);
        org.mockito.Mockito.when(routing.route(org.mockito.ArgumentMatchers.anyList(),
            org.mockito.ArgumentMatchers.any(com.carrental.modules.ai.AiRequestDeadline.class)))
            .thenAnswer(a -> facts.route(a.getArgument(0)));
        var locations = mock(LocationService.class);
        org.mockito.Mockito.when(locations.activeCatalog(USER)).thenAnswer(a -> List.copyOf(facts.views.values()));
        var clock = new StepClock(Instant.parse("2027-02-01T00:00:00Z"), Instant.parse("2027-02-01T00:31:00Z"),
            new java.util.concurrent.atomic.AtomicInteger(), ZoneOffset.UTC); // 07:00 at request start, 07:31 later
        var response = new com.carrental.modules.ai.itinerary.service.ItineraryPreviewService(locations, routing, clock)
            .preview(USER, new ItineraryPreviewRequest(LocalDate.parse("2027-02-01"), "08:30", "12:00", "s", null));
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status(), "a closes 09:00; s 08:30-09:00 leaves no room");
        assertEquals(List.of(new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "08:30", "12:00", "a", "Điểm a", 2)),
            response.suggestions(), "07:30 was future at request start but is past when suggested");
    }

    @Test void lateWindowsStayWithinTheDay() {
        var facts = complete(List.of(open("s", "x", 1), open("a", "x", 2)), 600);
        facts.leg("s", "a", 1000, 3600 * 3); // 3-hour leg out of s; a->s stays 10 minutes
        var response = preview(facts, "2027-02-10", "21:00", "23:00", "s");
        assertEquals(Status.NO_FEASIBLE_PLAN, response.status());
        assertEquals("Lý do với từng điểm sau điểm đầu 'Điểm s': quá nửa đêm: Điểm a.",
            response.notices().get(response.notices().size() - 1));
        assertEquals(List.of(
                new Suggestion(ItineraryPreviewResponse.SUGGEST_EARLIER_START, "19:00", "23:00", "s", "Điểm s", 2),
                new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, "21:00", "23:00", "a", "Điểm a", 2)),
            response.suggestions(), "a later end is capped at 23:59 and still past midnight; 19:00 start reaches a 22:30-23:00");
    }
}
