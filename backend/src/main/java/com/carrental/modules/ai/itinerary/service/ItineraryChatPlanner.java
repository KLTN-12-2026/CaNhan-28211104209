package com.carrental.modules.ai.itinerary.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.Status;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.security.Actor;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * C-ITIN-CHAT (14/12/2026): a one-day sightseeing plan for the chat, from a branch, a date and a time window. The
 * backend preview does all planning and checking; this class only picks which catalog place to start from (the
 * nearest usable ones by straight-line distance, then id) and tries at most {@link #MAX_TRIES} of them within the
 * chat request's own deadline. No language model, nothing saved.
 */
@Service
public class ItineraryChatPlanner {
    public static final int MAX_TRIES = 3;
    /** {@link Outcome#reason()} when the time budget ran out or routing did not answer; any other reason is a refusal text. */
    public static final String BUDGET = "BUDGET", ROUTING = "ROUTING";
    private static final Duration RESERVE = Duration.ofSeconds(3);

    public enum Kind { VALIDATED, NOT_FOUND, NEEDS_DATA, NO_CANDIDATE, UNAVAILABLE }

    /**
     * kind VALIDATED carries the plan; NOT_FOUND the last NO_FEASIBLE_PLAN (with its verified suggestions);
     * NEEDS_DATA the preview's data gap; NO_CANDIDATE when no active place has a duration and opening hours that day;
     * UNAVAILABLE when routing, the branch or the time budget stopped the search ({@code reason} is safe to show).
     */
    public record Outcome(Kind kind, ItineraryPreviewResponse plan, String branchName, int tries, String reason) {}

    private final ItineraryPreviewService preview;
    private final LocationService locations;
    private final BranchService branches;

    public ItineraryChatPlanner(ItineraryPreviewService preview, LocationService locations, BranchService branches) {
        this.preview = preview;
        this.locations = locations;
        this.branches = branches;
    }

    public Outcome suggest(Actor actor, String branchId, LocalDate date, LocalTime start, LocalTime end,
                           AiRequestDeadline deadline) {
        BranchService.Coordinates branch;
        try {
            branch = branches.activeCoordinates(branchId);
        } catch (DomainException e) {
            return new Outcome(Kind.UNAVAILABLE, null, null, 0, e.getMessage());
        }
        var starts = startCandidates(locations.activeCatalog(actor), branch, date);
        if (starts.isEmpty()) return new Outcome(Kind.NO_CANDIDATE, null, branch.name(), 0, null);
        var queue = new LinkedHashSet<String>();
        queue.add(starts.get(0).id());
        int next = 1, tries = 0;
        ItineraryPreviewResponse last = null;
        while (!queue.isEmpty() && tries < MAX_TRIES) {
            String startId = queue.iterator().next();
            queue.remove(startId);
            if (lowBudget(deadline)) return new Outcome(Kind.UNAVAILABLE, last, branch.name(), tries, BUDGET);
            ItineraryPreviewResponse r;
            try {
                tries++;
                r = preview.preview(actor, new ItineraryPreviewRequest(date, hhmm(start), hhmm(end), startId, null,
                    branch.branchId(), true), deadline);
            } catch (DomainException e) {
                return new Outcome(Kind.UNAVAILABLE, last, branch.name(), tries, e.getMessage());
            } catch (AiRequestDeadline.DeadlineExceededException e) {
                return new Outcome(Kind.UNAVAILABLE, last, branch.name(), tries, BUDGET);
            }
            if (r.status() == Status.VALIDATED) return new Outcome(Kind.VALIDATED, r, branch.name(), tries, null);
            if (r.status() == Status.UNAVAILABLE)
                return new Outcome(Kind.UNAVAILABLE, r, branch.name(), tries, ROUTING);
            last = r;
            if (queue.isEmpty()) {
                // A start the preview itself verified for the same window comes first; then the next nearest place.
                r.suggestions().stream()
                    .filter(s -> ItineraryPreviewResponse.SUGGEST_OTHER_START.equals(s.kind())
                        && hhmm(start).equals(s.startTime()) && hhmm(end).equals(s.endTime()))
                    .map(ItineraryPreviewResponse.Suggestion::startLocationId)
                    .findFirst().ifPresent(queue::add);
                while (queue.isEmpty() && next < starts.size()) queue.add(starts.get(next++).id());
            }
        }
        if (last != null && last.status() == Status.NEEDS_DATA)
            return new Outcome(Kind.NEEDS_DATA, last, branch.name(), tries, null);
        return new Outcome(Kind.NOT_FOUND, last, branch.name(), tries, null);
    }

    /**
     * Places that can start a plan that day, nearest to the branch first (straight line), ties by id; only places in
     * the branch's area (C-ITIN-AREA), which the preview itself requires of a start.
     */
    List<PublicView> startCandidates(List<PublicView> catalog, BranchService.Coordinates branch, LocalDate date) {
        double lat = branch.latitude().doubleValue(), lon = branch.longitude().doubleValue();
        var out = new ArrayList<PublicView>();
        for (var v : catalog) {
            if (!BranchArea.contains(branch, v) || v.metadata() == null) continue;
            Integer duration = v.metadata().durationMinutes();
            if (duration == null || duration <= 0) continue;
            if (preview.effectiveIntervals(v.metadata(), date).isEmpty()) continue;
            out.add(v);
        }
        out.sort(Comparator.<PublicView>comparingDouble(v -> meters(lat, lon, v.latitude().doubleValue(),
            v.longitude().doubleValue())).thenComparing(PublicView::id));
        return out;
    }

    /** C-ITIN-CHAT2: radius and size of the reference list shown when no plan could be made (the branch's area). */
    public static final double NEARBY_KM = BranchArea.KM;
    public static final int NEARBY_LIMIT = 5;

    /** One catalog place near a branch: straight-line distance only, nothing about routes or opening hours. */
    public record Place(String id, String name, String categoryName, double km) {}

    /**
     * C-ITIN-CHAT2 (14/12/2026): up to {@link #NEARBY_LIMIT} ACTIVE catalog places within {@link #NEARBY_KM} km in a
     * straight line of an ACTIVE branch with coordinates, nearest first, ties by id. Places without hours or duration
     * are listed too; no routing call is made. Null when the branch cannot be located.
     */
    public List<Place> nearby(Actor actor, String branchId) {
        BranchService.Coordinates branch;
        try {
            branch = branches.activeCoordinates(branchId);
        } catch (DomainException e) {
            return null;
        }
        return BranchArea.nearestFirst(branch, locations.activeCatalog(actor)).stream().limit(NEARBY_LIMIT)
            .map(v -> new Place(v.id(), v.name(), v.categoryName(), BranchArea.km(branch, v))).toList();
    }

    private static boolean lowBudget(AiRequestDeadline deadline) {
        try {
            return deadline.remaining().compareTo(RESERVE) < 0;
        } catch (AiRequestDeadline.DeadlineExceededException e) {
            return true;
        }
    }

    static String hhmm(LocalTime t) {
        return String.format("%02d:%02d", t.getHour(), t.getMinute());
    }

    static double meters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6_371_000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2);
        double dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }
}
