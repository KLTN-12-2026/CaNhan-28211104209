package com.carrental.modules.ai.itinerary.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.*;
import com.carrental.modules.ai.routing.OsrmRoutingClient;
import com.carrental.security.Actor;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.security.VerifiedEmailGuard;
import com.carrental.modules.location.service.CatalogRevision;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.LocationService.PublicView;
import com.carrental.modules.location.service.VisitMetadata;
import com.carrental.modules.location.service.VisitMetadata.Interval;
import com.carrental.modules.location.service.VisitMetadata.State;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
public class ItineraryPreviewService {
    @org.springframework.beans.factory.annotation.Autowired private VerifiedEmailGuard emailVerification;
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final String CONTRACT_VERSION = "kdrive-itinerary-v1";
    private static final int PLAN_VERSION = 1;

    private final LocationService locationService;
    private final OsrmRoutingClient osrmRoutingClient;
    private final Clock clock;
    private final BranchService branchService;

    private record Endpoint(String type, String id, OsrmRoutingClient.Point point) {
        static Endpoint location(PublicView view) {
            return new Endpoint("LOCATION", view.id(), new OsrmRoutingClient.Point(
                view.latitude().doubleValue(), view.longitude().doubleValue()));
        }
    }
    private record Pair(Endpoint from, Endpoint to) {}
    /** One request's immutable branch selection and directed routing memo, also shared with suggestions. */
    private static final class RouteContext {
        final BranchService.Coordinates branch;
        final boolean returnToBranch;
        final Map<Pair, LegResult> memo = new HashMap<>();
        RouteContext(BranchService.Coordinates branch, boolean returnToBranch) {
            this.branch = branch;
            this.returnToBranch = returnToBranch;
        }
        Endpoint branchEndpoint() {
            return new Endpoint("BRANCH", branch.branchId(), new OsrmRoutingClient.Point(
                branch.latitude().doubleValue(), branch.longitude().doubleValue()));
        }
    }

    public record EffectiveInterval(int startMinute, int endMinute) {}

    public record VerifiedSchedule(
        CriteriaInfo criteria,
        List<String> orderedIds,
        List<PublicView> orderedLocations,
        List<ScheduleItem> items,
        Totals totals,
        String fingerprint
    ) {}

    @org.springframework.beans.factory.annotation.Autowired
    public ItineraryPreviewService(
            LocationService locationService,
            OsrmRoutingClient osrmRoutingClient,
            Clock clock, BranchService branchService) {
        this.locationService = locationService;
        this.osrmRoutingClient = osrmRoutingClient;
        this.clock = clock;
        this.branchService = branchService;
    }

    public ItineraryPreviewService(LocationService locations, OsrmRoutingClient routing, Clock clock) {
        this(locations, routing, clock, null);
    }

    public ItineraryPreviewResponse preview(Actor actor, ItineraryPreviewRequest request) {
        return preview(actor, request, AiRequestDeadline.start(AiRequestDeadline.Operation.ITINERARY_PREVIEW));
    }

    /** G4: the controller passes one deadline shared by the search and the explanation that follows it. */
    public ItineraryPreviewResponse preview(Actor actor, ItineraryPreviewRequest request, AiRequestDeadline deadline) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(actor);
        actor.require("USER");
        validateRequest(request);

        ZonedDateTime nowVn = ZonedDateTime.now(clock.withZone(VN_ZONE));
        LocalDate today = nowVn.toLocalDate();
        if (request.tripDate().isBefore(today)) {
            throw DomainException.bad("Ngày hành trình không được ở trong quá khứ.");
        }
        if (request.tripDate().isAfter(today.plusDays(90))) {
            throw DomainException.bad("Ngày hành trình chỉ được lên lịch trong vòng 90 ngày tới.");
        }

        LocalTime startTime = request.parsedStartTime();
        LocalTime endTime = request.parsedEndTime();
        if (!startTime.isBefore(endTime)) {
            throw DomainException.bad("Giờ bắt đầu phải trước giờ kết thúc.");
        }

        // Chặn giờ hôm nay đã qua (F03)
        if (request.tripDate().isEqual(today) && startTime.isBefore(nowVn.toLocalTime())) {
            throw DomainException.bad("Giờ bắt đầu trong ngày hôm nay phải ở tương lai.");
        }

        List<PublicView> catalog = locationService.activeCatalog(actor);
        PublicView startLocation = catalog.stream()
            .filter(l -> l.id().equals(request.startLocationId()))
            .findFirst()
            .orElseThrow(() -> DomainException.bad("Địa điểm bắt đầu không tồn tại trong danh mục hoạt động."));

        CriteriaInfo criteria = new CriteriaInfo(
            CONTRACT_VERSION,
            PLAN_VERSION,
            request.tripDate().toString(),
            request.startTime(),
            request.endTime(),
            startLocation.id(),
            startLocation.name(),
            request.preferredCategoryId()
        );

        var branch = request.startBranchId() == null ? null : branchService.activeCoordinates(request.startBranchId());
        RouteContext legs = new RouteContext(branch, request.returnToBranch());
        ItineraryPreviewResponse result = plan(criteria, catalog, startLocation, request.tripDate(), startTime, endTime,
            request.preferredCategoryId(), deadline, legs);
        // RT-ITIN-NOPLAN: suggestions only after the full search; an early stop (start closed that day) stays
        // free of routing calls (G6-R1).
        if (result.status() != Status.NO_FEASIBLE_PLAN || result.planSource() == null) {
            return result;
        }
        return result.withSuggestions(suggestions(criteria, catalog, startLocation, request.tripDate(), startTime,
            endTime, request.preferredCategoryId(), deadline, legs));
    }

    /** One plan for fixed criteria: the procedure used for the preview and, unchanged, for every suggestion. */
    private ItineraryPreviewResponse plan(CriteriaInfo criteria, List<PublicView> catalog, PublicView startLocation,
            LocalDate tripDate, LocalTime startTime, LocalTime endTime, String preferredCategoryId,
            AiRequestDeadline deadline, RouteContext legs) {
        if (startLocation.metadata() == null || startLocation.metadata().durationMinutes() == null) {
            return needsData(criteria, List.of("Địa điểm bắt đầu thiếu thông tin lịch trình hoặc thời lượng tham quan được kiểm chứng."));
        }

        List<EffectiveInterval> startIntervals = effectiveIntervals(startLocation.metadata(), tripDate);
        if (startIntervals.isEmpty()) {
            // RT-ITIN-P1A: missing verified hours is a data gap (NEEDS_DATA), not proof that the place is closed.
            if (startLocation.metadata().hoursOn(tripDate).state() == State.UNKNOWN) {
                return needsData(criteria, List.of("Địa điểm bắt đầu '" + startLocation.name()
                    + "' chưa có giờ mở cửa được kiểm chứng cho ngày " + tripDate + "; chưa thể kết luận địa điểm đóng cửa."));
            }
            return noFeasiblePlan(criteria, List.of(startLocation.id()),
                List.of("Địa điểm bắt đầu '" + startLocation.name() + "' đóng cửa vào ngày " + tripDate + "."));
        }

        // Tập ứng viên hữu hạn, không phụ thuộc thứ tự/tên catalog: điểm đầu, rồi loại ưu tiên, rồi ID (G6.2)
        ItineraryCandidateSelector.Selection selection = ItineraryCandidateSelector.select(
            catalog, startLocation, preferredCategoryId,
            view -> !effectiveIntervals(view.metadata(), tripDate).isEmpty());

        CandidateSet candidateSet = candidateSet(selection);
        if (selection.eligibleCount() < 2) {
            return needsData(criteria, List.of("Không đủ địa điểm có thông tin mở cửa hợp lệ để lập hành trình tối thiểu 2 điểm.",
                    closedVersusUnknown(catalog, startLocation, tripDate)))
                .withPlanContext(null, candidateSet);
        }

        // G3 (RT-ITIN-P2-SEARCH): the backend chooses the order itself. Every 2..4 stop order of the finite
        // candidate set is examined and ranked; no language model proposes or filters the order.
        var searched = searchFeasibleOrder(criteria, selection.candidates(), preferredCategoryId,
            tripDate, startTime, endTime, deadline, legs);
        boolean concluded = searched.status() == Status.VALIDATED || searched.status() == Status.NO_FEASIBLE_PLAN;
        return searched.withPlanContext(concluded ? ItineraryPreviewResponse.PLAN_SOURCE_BACKEND_SEARCH : null, candidateSet);
    }

    private static CandidateSet candidateSet(ItineraryCandidateSelector.Selection selection) {
        return new CandidateSet(
            selection.eligibleCount(),
            selection.candidates().stream().map(PublicView::id).toList(),
            selection.excluded().stream().map(e -> new ExcludedLocation(e.locationId(), e.reason().name())).toList(),
            selection.truncatedIds());
    }

    /** Longest order examined by the backend search: start plus three stops. */
    static final int MAX_STOPS = 4;

    private static final class SearchState {
        final RouteContext legs;
        SearchState(RouteContext legs) { this.legs = legs; }
        List<PublicView> best;
        int[] bestKey;
        int examined;
        /** First order rejected as infeasible (candidates in ID order): its reason explains a NO_FEASIBLE_PLAN. */
        ItineraryPreviewResponse firstFailure;
        ItineraryPreviewResponse unavailable;
        /**
         * RT-ITIN-NOPLAN: why each 2-stop order failed. Every longer order extends one of them, so when no order
         * fits these reasons explain the whole search. startFailure: the start alone does not fit.
         */
        final Map<Failure, List<String>> pairFailures = new EnumMap<>(Failure.class);
        Failure startFailure;
    }

    private ItineraryPreviewResponse searchFeasibleOrder(
            CriteriaInfo criteria,
            List<PublicView> candidates,
            String preferredCategoryId,
            LocalDate tripDate,
            LocalTime startTime,
            LocalTime endTime,
            AiRequestDeadline deadline,
            RouteContext legs) {
        var state = new SearchState(legs);
        var prefix = new ArrayList<PublicView>();
        prefix.add(candidates.get(0));
        extendSearch(state, criteria, candidates, prefix, preferredCategoryId, tripDate, startTime, endTime, deadline);
        if (state.unavailable != null) {
            return state.unavailable;
        }
        if (state.best == null) {
            var notices = new ArrayList<String>(state.firstFailure == null ? List.of() : state.firstFailure.notices());
            notices.add("Đã xét toàn bộ " + state.examined + " thứ tự 2–" + MAX_STOPS
                + " điểm trong " + candidates.size() + " địa điểm ứng viên; không có thứ tự khả thi.");
            String reasons = reasonSummary(state, candidates.get(0), startTime, endTime);
            if (reasons != null) notices.add(reasons);
            return noFeasiblePlan(criteria, state.firstFailure == null ? List.of(candidates.get(0).id())
                : state.firstFailure.orderedLocationIds(), notices);
        }
        // The winner's legs are already in the shared pair cache; save recomputes the same pair legs.
        ScheduleComputationResult chosen = computeSchedule(criteria, state.best, tripDate, startTime, endTime, deadline, state.legs);
        if (chosen.errorResponse != null) {
            return chosen.errorResponse;
        }
        return new ItineraryPreviewResponse(
            Status.VALIDATED,
            criteria,
            state.best.stream().map(PublicView::id).toList(),
            chosen.items,
            chosen.totals,
            chosen.fingerprint,
            List.of()
        ).withBranchJourney(chosen.branchJourney);
    }

    private void extendSearch(
            SearchState state,
            CriteriaInfo criteria,
            List<PublicView> candidates,
            List<PublicView> prefix,
            String preferredCategoryId,
            LocalDate tripDate,
            LocalTime startTime,
            LocalTime endTime,
            AiRequestDeadline deadline) {
        if (prefix.size() >= MAX_STOPS || state.unavailable != null) {
            return;
        }
        for (PublicView next : candidates) {
            if (prefix.contains(next)) {
                continue;
            }
            prefix.add(next);
            List<PublicView> chain = List.copyOf(prefix);
            state.examined++;
            ScheduleComputationResult result = computePrefix(criteria, chain, tripDate, startTime, endTime, deadline, state.legs);
            if (result.errorResponse == null) {
                ScheduleComputationResult complete = finishAtBranch(result, criteria, chain, endTime, deadline, state.legs);
                if (complete.errorResponse == null) {
                    Totals ranking = complete.totals;
                    if (complete.branchJourney != null) ranking = new Totals(ranking.totalDwellMinutes(),
                        ranking.totalWaitMinutes(), complete.branchJourney.totalTravelMinutes(),
                        complete.branchJourney.totalDistanceKm() * 1000, ranking.locationCount());
                    consider(state, chain, ranking, preferredCategoryId);
                } else if (complete.errorResponse.status() == Status.UNAVAILABLE) {
                    state.unavailable = complete.errorResponse;
                } else if (state.firstFailure == null) state.firstFailure = complete.errorResponse;
                // A failed return leg cannot prune an otherwise feasible prefix: a later stop may return.
                extendSearch(state, criteria, candidates, prefix, preferredCategoryId, tripDate, startTime, endTime, deadline);
            } else if (result.errorResponse.status() == Status.UNAVAILABLE) {
                state.unavailable = result.errorResponse;
            } else {
                if (state.firstFailure == null) state.firstFailure = result.errorResponse;
                if (chain.size() == 2 && result.failure != null) {
                    if (result.failedStop == 0) state.startFailure = result.failure;
                    else if (result.failedStop > 0)
                        state.pairFailures.computeIfAbsent(result.failure, f -> new ArrayList<>()).add(next.name());
                }
            }
            // A failing prefix fails every extension: earlier stops never depend on later ones.
            prefix.remove(prefix.size() - 1);
            if (state.unavailable != null) {
                return;
            }
        }
    }

    private LegResult memoLeg(RouteContext legs, PublicView from, PublicView to, AiRequestDeadline deadline) {
        return memoLeg(legs, Endpoint.location(from), Endpoint.location(to), deadline);
    }

    private LegResult memoLeg(RouteContext legs, Endpoint from, Endpoint to, AiRequestDeadline deadline) {
        return legs.memo.computeIfAbsent(new Pair(from, to), key -> {
            var estimate = route(List.of(from.point(), to.point()), deadline);
            if (estimate.status() != OsrmRoutingClient.Status.VERIFIED) {
                return new LegResult(estimate.status(), null);
            }
            if (estimate.distanceMeters() != null && estimate.durationSeconds() != null) {
                return new LegResult(OsrmRoutingClient.Status.VERIFIED,
                    new OsrmRoutingClient.Leg(estimate.distanceMeters(), estimate.durationSeconds()));
            }
            if (estimate.legs() != null && estimate.legs().size() == 1) {
                return new LegResult(OsrmRoutingClient.Status.VERIFIED, estimate.legs().get(0));
            }
            return new LegResult(OsrmRoutingClient.Status.NO_ROUTE, null);
        });
    }

    /** Ranking: more preferred-category stops, then more stops, then less travel+wait, then smaller ID list. */
    private static void consider(SearchState state, List<PublicView> chain, Totals totals, String preferredCategoryId) {
        boolean preference = preferredCategoryId != null && !preferredCategoryId.isBlank();
        int preferred = preference ? (int) chain.stream().filter(v -> preferredCategoryId.equals(v.categoryId())).count() : 0;
        int[] key = {-preferred, -chain.size(), totals.totalTravelMinutes() + totals.totalWaitMinutes()};
        if (state.best == null || compareCandidates(key, ids(chain), state.bestKey, ids(state.best)) < 0) {
            state.best = chain;
            state.bestKey = key;
        }
    }

    private static List<String> ids(List<PublicView> chain) { return chain.stream().map(PublicView::id).toList(); }

    static int compareCandidates(int[] key, List<String> ids, int[] otherKey, List<String> otherIds) {
        for (int i = 0; i < key.length; i++) {
            if (key[i] != otherKey[i]) return Integer.compare(key[i], otherKey[i]);
        }
        for (int i = 0; i < Math.min(ids.size(), otherIds.size()); i++) {
            int c = ids.get(i).compareTo(otherIds.get(i));
            if (c != 0) return c;
        }
        return Integer.compare(ids.size(), otherIds.size());
    }

    /** RT-ITIN-NOPLAN: one line saying why no order fits, grouped by reason, places in candidate order. */
    static String reasonSummary(SearchState state, PublicView start, LocalTime startTime, LocalTime endTime) {
        if (state.startFailure != null) {
            String why = switch (state.startFailure) {
                case PAST_END -> "tham quan xong sau giờ kết thúc " + endTime;
                case CLOSED_ON_ARRIVAL -> "không có khung giờ mở cửa đủ thời gian tham quan khi bắt đầu lúc " + startTime;
                default -> "tham quan xong sau nửa đêm";
            };
            return "Lý do: riêng điểm đầu '" + start.name() + "' đã không vừa khung giờ " + startTime + "–" + endTime
                + " (" + why + ").";
        }
        if (state.pairFailures.isEmpty()) return null;
        var parts = new ArrayList<String>();
        state.pairFailures.forEach((failure, names) -> parts.add(switch (failure) {
            case PAST_END -> "tham quan xong sau giờ kết thúc " + endTime;
            case CLOSED_ON_ARRIVAL -> "không còn khung giờ mở cửa đủ thời gian tham quan khi tới";
            case NO_ROUTE -> "không có tuyến lái xe từ điểm đầu";
            case PAST_MIDNIGHT -> "quá nửa đêm";
        } + ": " + String.join(", ", names)));
        return "Lý do với từng điểm sau điểm đầu '" + start.name() + "': " + String.join("; ", parts) + ".";
    }

    /** RT-ITIN-NOPLAN: time changes tried in order, smallest first: {start delta, end delta} in minutes. */
    private static final int[][] TIME_TRIES = {{0, 60}, {-60, 0}, {0, 120}, {-120, 0}, {0, 180}};
    static final int MAX_START_TRIES = 3;
    static final int MAX_START_SUGGESTIONS = 2;
    /** Suggestions stop when less than this is left of the preview budget. */
    private static final Duration SUGGESTION_RESERVE = Duration.ofSeconds(5);
    private static final int LAST_MINUTE = 23 * 60 + 59;

    /**
     * RT-ITIN-NOPLAN: alternatives offered with NO_FEASIBLE_PLAN. Each is kept only when {@link #plan} — the
     * preview procedure itself, sharing this request's leg cache — returns VALIDATED for it. Nothing else is
     * relaxed (date, preferred category, stop count) and the main result is never changed. Routing that fails or
     * a budget running low ends the search with what was found so far.
     */
    private List<Suggestion> suggestions(CriteriaInfo base, List<PublicView> catalog, PublicView start,
            LocalDate tripDate, LocalTime startTime, LocalTime endTime, String preferredCategoryId,
            AiRequestDeadline deadline, RouteContext legs) {
        var out = new ArrayList<Suggestion>();
        try {
            {
                int startMin = startTime.getHour() * 60 + startTime.getMinute();
                int endMin = endTime.getHour() * 60 + endTime.getMinute();
                var tried = new HashSet<String>();
                for (int[] delta : TIME_TRIES) {
                    int s = startMin + delta[0];
                    int e = Math.min(endMin + delta[1], LAST_MINUTE);
                    if (s < 0 || (delta[1] > 0 && e <= endMin) || !tried.add(s + "-" + e)) continue;
                    LocalTime ns = LocalTime.of(s / 60, s % 60);
                    LocalTime ne = LocalTime.of(e / 60, e % 60);
                    // Read the clock now, not at request start: the search may have crossed the suggested minute.
                    ZonedDateTime nowVn = ZonedDateTime.now(clock.withZone(VN_ZONE));
                    if (tripDate.equals(nowVn.toLocalDate()) && ns.isBefore(nowVn.toLocalTime())) continue;
                    if (budgetLow(deadline)) return out;
                    var r = plan(criteria(tripDate, ns, ne, start, preferredCategoryId), catalog, start, tripDate, ns, ne,
                        preferredCategoryId, deadline, legs);
                    if (r.status() == Status.UNAVAILABLE) return out;
                    if (r.status() == Status.VALIDATED) {
                        out.add(new Suggestion(delta[1] > 0 ? ItineraryPreviewResponse.SUGGEST_LATER_END
                            : ItineraryPreviewResponse.SUGGEST_EARLIER_START, ns.toString(), ne.toString(),
                            start.id(), start.name(), r.orderedLocationIds().size()));
                        break;
                    }
                }
            }
            var others = ItineraryCandidateSelector.select(catalog, start, preferredCategoryId,
                view -> !effectiveIntervals(view.metadata(), tripDate).isEmpty()).candidates();
            int tries = 0, found = 0;
            for (PublicView alt : others.subList(1, others.size())) {
                if (tries++ >= MAX_START_TRIES || found >= MAX_START_SUGGESTIONS || budgetLow(deadline)) break;
                var r = plan(criteria(tripDate, startTime, endTime, alt, preferredCategoryId), catalog, alt, tripDate,
                    startTime, endTime, preferredCategoryId, deadline, legs);
                if (r.status() == Status.UNAVAILABLE) break;
                if (r.status() == Status.VALIDATED) {
                    found++;
                    out.add(new Suggestion(ItineraryPreviewResponse.SUGGEST_OTHER_START, startTime.toString(),
                        endTime.toString(), alt.id(), alt.name(), r.orderedLocationIds().size()));
                }
            }
        } catch (DomainException | AiRequestDeadline.DeadlineExceededException stop) {
            // Capacity or budget ran out while looking for alternatives: keep what was verified so far.
        }
        return out;
    }

    private static boolean budgetLow(AiRequestDeadline deadline) {
        return deadline.remaining().compareTo(SUGGESTION_RESERVE) < 0;
    }

    private static CriteriaInfo criteria(LocalDate tripDate, LocalTime start, LocalTime end, PublicView startLocation,
            String preferredCategoryId) {
        return new CriteriaInfo(CONTRACT_VERSION, PLAN_VERSION, tripDate.toString(), start.toString(), end.toString(),
            startLocation.id(), startLocation.name(), preferredCategoryId);
    }

    public VerifiedSchedule revalidateOrderedLocations(
            Actor actor,
            LocalDate tripDate,
            String startTimeStr,
            String endTimeStr,
            String startLocationId,
            String preferredCategoryId,
            List<String> orderedLocationIds,
            String expectedFingerprint) {
        return revalidateOrderedLocations(actor, tripDate, startTimeStr, endTimeStr, startLocationId,
            preferredCategoryId, orderedLocationIds, expectedFingerprint,
            AiRequestDeadline.start(AiRequestDeadline.Operation.ITINERARY_SAVE));
    }

    public VerifiedSchedule revalidateOrderedLocations(
            Actor actor,
            LocalDate tripDate,
            String startTimeStr,
            String endTimeStr,
            String startLocationId,
            String preferredCategoryId,
            List<String> orderedLocationIds,
            String expectedFingerprint,
            AiRequestDeadline deadline) {
        actor.require("USER");
        if (orderedLocationIds == null || orderedLocationIds.size() < 2 || orderedLocationIds.size() > 4) {
            throw DomainException.bad("Danh sách địa điểm lưu phải có từ 2 đến 4 điểm.");
        }
        for (String id : orderedLocationIds) {
            if (id == null || id.isBlank()) {
                throw DomainException.bad("Danh sách địa điểm lưu không được chứa phần tử trống.");
            }
        }
        if (new HashSet<>(orderedLocationIds).size() != orderedLocationIds.size()) {
            throw DomainException.bad("Các địa điểm trong lộ trình không được trùng lặp.");
        }
        if (startLocationId == null || startLocationId.isBlank()) {
            throw DomainException.bad("Điểm xuất phát không được để trống.");
        }
        if (!orderedLocationIds.get(0).equals(startLocationId)) {
            throw DomainException.bad("Địa điểm đầu tiên trong lộ trình phải là điểm xuất phát.");
        }

        LocalTime startTime;
        LocalTime endTime;
        try {
            startTime = LocalTime.parse(startTimeStr);
            endTime = LocalTime.parse(endTimeStr);
        } catch (DateTimeParseException e) {
            throw DomainException.bad("Định dạng giờ không hợp lệ (HH:mm).");
        }
        if (!startTime.isBefore(endTime)) {
            throw DomainException.bad("Giờ bắt đầu phải trước giờ kết thúc.");
        }

        ZonedDateTime nowVn = ZonedDateTime.now(clock.withZone(VN_ZONE));
        LocalDate today = nowVn.toLocalDate();
        if (tripDate.isBefore(today)) {
            throw DomainException.bad("Ngày hành trình không được ở trong quá khứ.");
        }
        if (tripDate.isAfter(today.plusDays(90))) {
            throw DomainException.bad("Ngày hành trình chỉ được lên lịch trong vòng 90 ngày tới.");
        }
        if (tripDate.isEqual(today) && startTime.isBefore(nowVn.toLocalTime())) {
            throw DomainException.bad("Giờ bắt đầu trong ngày hôm nay phải ở tương lai.");
        }

        List<PublicView> catalog = locationService.activeCatalog(actor);
        Map<String, PublicView> viewMap = new HashMap<>();
        for (PublicView v : catalog) {
            viewMap.put(v.id(), v);
        }

        List<PublicView> orderedLocations = new ArrayList<>();
        for (String id : orderedLocationIds) {
            PublicView view = viewMap.get(id);
            if (view == null) {
                throw DomainException.conflict("Địa điểm trong lộ trình không còn hoạt động hoặc không tồn tại.");
            }
            if (view.metadata() == null || view.metadata().durationMinutes() == null || view.metadata().durationMinutes() <= 0) {
                throw DomainException.bad("Địa điểm '" + view.name() + "' thiếu dữ liệu thời lượng tham quan hợp lệ.");
            }
            orderedLocations.add(view);
        }

        PublicView startLocation = orderedLocations.get(0);
        CriteriaInfo criteria = new CriteriaInfo(
            CONTRACT_VERSION,
            PLAN_VERSION,
            tripDate.toString(),
            startTimeStr,
            endTimeStr,
            startLocation.id(),
            startLocation.name(),
            preferredCategoryId
        );

        ScheduleComputationResult scheduleResult = computeSchedule(
            criteria, orderedLocations, tripDate, startTime, endTime, deadline, new RouteContext(null, false));
        if (scheduleResult.errorResponse != null) {
            throw DomainException.conflict("Lịch trình không còn khả thi dựa trên thông tin hiện hành: "
                + String.join("; ", scheduleResult.errorResponse.notices()));
        }

        if (expectedFingerprint == null || !expectedFingerprint.equals(scheduleResult.fingerprint)) {
            throw DomainException.conflict("Dữ liệu hành trình hoặc thông tin địa điểm đã thay đổi so với thời điểm xem trước (Stale Fingerprint). Vui lòng xem trước lại.");
        }

        return new VerifiedSchedule(
            criteria,
            orderedLocationIds,
            orderedLocations,
            scheduleResult.items,
            scheduleResult.totals,
            scheduleResult.fingerprint
        );
    }

    /**
     * P2-M2.2 (G7.2): run inside the save's write transaction. Re-reads the stops under a shared lock and compares
     * each one's revision (same facts as the fingerprint) with the facts the route was re-verified against; a stop
     * that is gone, inactive or edited meanwhile is a 409, which rolls the whole save back.
     */
    public void confirmFactsUnchanged(Actor actor, VerifiedSchedule verified) {
        Map<String, PublicView> current = new HashMap<>();
        for (PublicView view : locationService.lockActiveForItinerary(actor, verified.orderedIds())) {
            current.put(view.id(), view);
        }
        for (PublicView checked : verified.orderedLocations()) {
            PublicView now = current.get(checked.id());
            if (now == null) {
                throw DomainException.conflict("Địa điểm '" + checked.name()
                    + "' vừa ngừng hoạt động hoặc không còn tồn tại. Vui lòng xem trước lại.");
            }
            if (!computeRevision(now).equals(computeRevision(checked))) {
                throw DomainException.conflict("Thông tin địa điểm '" + checked.name()
                    + "' vừa được cập nhật trong lúc lưu. Vui lòng xem trước lại.");
            }
        }
    }

    private static class ScheduleComputationResult {
        BranchJourney branchJourney;
        final List<ScheduleItem> items;
        final Totals totals;
        final String fingerprint;
        final ItineraryPreviewResponse errorResponse;
        /** RT-ITIN-NOPLAN: why the order is infeasible and which stop is to blame (0 = the start itself). */
        final Failure failure;
        final int failedStop;

        ScheduleComputationResult(List<ScheduleItem> items, Totals totals, String fingerprint) {
            this.items = items;
            this.totals = totals;
            this.fingerprint = fingerprint;
            this.errorResponse = null;
            this.failure = null;
            this.failedStop = -1;
        }

        ScheduleComputationResult(ItineraryPreviewResponse errorResponse) {
            this(errorResponse, null, -1);
        }

        ScheduleComputationResult(ItineraryPreviewResponse errorResponse, Failure failure, int failedStop) {
            this.items = null;
            this.totals = null;
            this.fingerprint = null;
            this.errorResponse = errorResponse;
            this.failure = failure;
            this.failedStop = failedStop;
        }
    }

    /**
     * Every leg is a directed 2-point OSRM route (G6.4b-F1): the same definition is used for
     * the backend search, the displayed schedule and save revalidation. A multi-waypoint route can impose
     * through-waypoint constraints and differ from the pair route used to choose the order.
     * {@code legs} is shared within one request so each directed pair is routed at most once.
     */
    private ScheduleComputationResult computeSchedule(
            CriteriaInfo criteria,
            List<PublicView> orderedLocations,
            LocalDate tripDate,
            LocalTime startTime,
            LocalTime endTime,
            AiRequestDeadline deadline,
            RouteContext legs) {
        var result = finishAtBranch(computePrefix(criteria, orderedLocations, tripDate, startTime, endTime, deadline, legs),
            criteria, orderedLocations, endTime, deadline, legs);
        if (result.errorResponse == null && result.branchJourney != null) {
            var signed = new ScheduleComputationResult(result.items, result.totals,
                "preview-branch:" + CatalogRevision.of(result.fingerprint, startTime.toString(),
                    legs.branch.toString(), Boolean.toString(legs.returnToBranch), result.branchJourney.toString()));
            signed.branchJourney = result.branchJourney;
            return signed;
        }
        return result;
    }

    private ScheduleComputationResult computePrefix(CriteriaInfo criteria, List<PublicView> locations,
            LocalDate date, LocalTime start, LocalTime end, AiRequestDeadline deadline, RouteContext routes) {
        BranchLeg outbound = null;
        LocalTime arrival = start;
        if (routes.branch != null) {
            LegResult leg = memoLeg(routes, routes.branchEndpoint(), Endpoint.location(locations.getFirst()), deadline);
            var error = branchLegError(leg, criteria, locations);
            if (error != null) return error;
            outbound = branchLeg(routes.branch, leg.leg());
            int minutes = parseMinutes(start.toString()) + outbound.travelMinutes();
            if (minutes >= 1440 || minutes > parseMinutes(end.toString()))
                return branchTooLate(criteria, locations);
            arrival = LocalTime.of(minutes / 60, minutes % 60);
        }
        var result = scheduleWith(criteria, locations, date, arrival, end,
            i -> memoLeg(routes, locations.get(i), locations.get(i + 1), deadline));
        if (result.errorResponse == null && outbound != null) {
            // Branch previews cannot be replayed as a location-only save even if branch fields are stripped.
            result = new ScheduleComputationResult(result.items, result.totals, "preview-branch:" + result.fingerprint);
            result.branchJourney = new BranchJourney(outbound, null,
                result.totals.totalTravelMinutes() + outbound.travelMinutes(),
                result.totals.totalDistanceMeters() / 1000.0 + outbound.distanceKm(), result.items.getLast().departure());
        }
        return result;
    }

    private ScheduleComputationResult finishAtBranch(ScheduleComputationResult prefix, CriteriaInfo criteria,
            List<PublicView> locations, LocalTime end, AiRequestDeadline deadline, RouteContext routes) {
        if (prefix.errorResponse != null || !routes.returnToBranch) return prefix;
        var leg = memoLeg(routes, Endpoint.location(locations.getLast()), routes.branchEndpoint(), deadline);
        var error = branchLegError(leg, criteria, locations);
        if (error != null) return error;
        BranchLeg inbound = branchLeg(routes.branch, leg.leg());
        int finish = parseMinutes(prefix.items.getLast().departure()) + inbound.travelMinutes();
        if (finish >= 1440 || finish > parseMinutes(end.toString())) return branchTooLate(criteria, locations);
        var journey = prefix.branchJourney;
        prefix.branchJourney = new BranchJourney(journey.outbound(), inbound,
            journey.totalTravelMinutes() + inbound.travelMinutes(), journey.totalDistanceKm() + inbound.distanceKm(),
            LocalTime.of(finish / 60, finish % 60).toString());
        return prefix;
    }

    private static BranchLeg branchLeg(BranchService.Coordinates branch, OsrmRoutingClient.Leg leg) {
        return new BranchLeg(branch.branchId(), branch.name(), (int) Math.ceil(leg.durationSeconds() / 60.0),
            leg.distanceMeters() / 1000.0);
    }

    private ScheduleComputationResult branchLegError(LegResult leg, CriteriaInfo criteria, List<PublicView> locations) {
        if (leg.status() == OsrmRoutingClient.Status.UNAVAILABLE)
            return new ScheduleComputationResult(unavailable(criteria, ids(locations),
                List.of("Dịch vụ định tuyến OSRM cho chặng chi nhánh hiện không khả dụng.")));
        if (leg.status() != OsrmRoutingClient.Status.VERIFIED || leg.leg() == null)
            return new ScheduleComputationResult(noFeasiblePlan(criteria, ids(locations),
                List.of("Không tìm được tuyến đường lái xe cho chặng chi nhánh.")), Failure.NO_ROUTE, -1);
        return null;
    }

    private ScheduleComputationResult branchTooLate(CriteriaInfo criteria, List<PublicView> locations) {
        return new ScheduleComputationResult(noFeasiblePlan(criteria, ids(locations),
            List.of("Chặng chi nhánh làm hành trình vượt quá giờ kết thúc trong ngày.")), Failure.PAST_END, -1);
    }

    /** RT-ITIN-NOPLAN: why one order is infeasible; enum order is the order of the reason summary. */
    enum Failure { PAST_END, CLOSED_ON_ARRIVAL, NO_ROUTE, PAST_MIDNIGHT }

    /** One leg between stop i and i+1, or why it is unusable. */
    private record LegResult(OsrmRoutingClient.Status status, OsrmRoutingClient.Leg leg) {}

    @FunctionalInterface
    private interface LegSource { LegResult at(int index); }

    /**
     * Schedules stops in order; legs are requested only when the previous stop fits, so a failing prefix
     * never triggers routing for later legs.
     */
    private ScheduleComputationResult scheduleWith(
            CriteriaInfo criteria,
            List<PublicView> orderedLocations,
            LocalDate tripDate,
            LocalTime startTime,
            LocalTime endTime,
            LegSource legSource) {
        List<String> orderedIds = orderedLocations.stream().map(PublicView::id).toList();
        LocalTime current = startTime;
        List<ScheduleItem> items = new ArrayList<>();
        List<Integer> dwellList = new ArrayList<>();
        List<Integer> waitList = new ArrayList<>();
        List<Integer> travelMinsList = new ArrayList<>();
        List<Double> distanceMetersList = new ArrayList<>();
        List<String> revisions = new ArrayList<>();

        for (int i = 0; i < orderedLocations.size(); i++) {
            PublicView loc = orderedLocations.get(i);
            revisions.add(computeRevision(loc));

            LocalTime arrival = current;
            int dwell = loc.metadata().durationMinutes();
            List<EffectiveInterval> intervals = effectiveIntervals(loc.metadata(), tripDate);

            int wait = calculateWaitMinutes(arrival, dwell, intervals);
            if (wait < 0) {
                return new ScheduleComputationResult(noFeasiblePlan(criteria, orderedIds,
                    List.of("Địa điểm '" + loc.name() + "' không có khung giờ mở cửa phù hợp cho thời điểm đến lúc " + arrival + ".")),
                    Failure.CLOSED_ON_ARRIVAL, i);
            }

            int arrivalMins = arrival.getHour() * 60 + arrival.getMinute();
            int departureMins = arrivalMins + wait + dwell;
            if (departureMins >= 24 * 60) {
                return new ScheduleComputationResult(noFeasiblePlan(criteria, orderedIds,
                    List.of("Thời gian kết thúc tham quan tại '" + loc.name() + "' vượt quá trong ngày.")),
                    Failure.PAST_MIDNIGHT, i);
            }

            LocalTime departure = LocalTime.of(departureMins / 60, departureMins % 60);
            if (departure.isAfter(endTime)) {
                return new ScheduleComputationResult(noFeasiblePlan(criteria, orderedIds,
                    List.of("Thời gian tham quan tại '" + loc.name() + "' kết thúc lúc " + departure
                        + ", vượt quá giờ kết thúc hành trình " + endTime + ".")),
                    Failure.PAST_END, i);
            }

            Integer travelMinutes = null;
            Double travelDistanceMeters = null;
            if (i < orderedLocations.size() - 1) {
                LegResult legResult = legSource.at(i);
                if (legResult.status() == OsrmRoutingClient.Status.UNAVAILABLE) {
                    return new ScheduleComputationResult(unavailable(criteria, orderedIds,
                        List.of("Dịch vụ định tuyến OSRM hiện không khả dụng.")));
                }
                if (legResult.status() != OsrmRoutingClient.Status.VERIFIED || legResult.leg() == null) {
                    return new ScheduleComputationResult(noFeasiblePlan(criteria, orderedIds,
                        List.of("Không tìm được tuyến đường lái xe khả thi giữa các điểm tham quan đã chọn.")),
                        Failure.NO_ROUTE, i + 1);
                }
                OsrmRoutingClient.Leg leg = legResult.leg();
                travelDistanceMeters = leg.distanceMeters();
                travelMinutes = (int) Math.ceil(leg.durationSeconds() / 60.0);
                int nextArrivalMins = departureMins + travelMinutes;
                if (nextArrivalMins >= 24 * 60) {
                    return new ScheduleComputationResult(noFeasiblePlan(criteria, orderedIds,
                        List.of("Thời gian di chuyển từ '" + loc.name() + "' đến điểm kế tiếp vượt quá trong ngày.")),
                        Failure.PAST_MIDNIGHT, i + 1);
                }
                current = LocalTime.of(nextArrivalMins / 60, nextArrivalMins % 60);
            }

            dwellList.add(dwell);
            waitList.add(wait);
            travelMinsList.add(travelMinutes);
            distanceMetersList.add(travelDistanceMeters);

            var hoursEvidence = loc.metadata().hoursEvidence();
            var durationEvidence = loc.metadata().durationEvidence();
            String fullHours = formatHoursDescription(intervals);

            items.add(new ScheduleItem(
                i + 1,
                loc.id(),
                loc.name(),
                loc.categoryName(),
                loc.latitude().doubleValue(),
                loc.longitude().doubleValue(),
                arrival.toString(),
                departure.toString(),
                dwell,
                wait,
                travelMinutes,
                travelDistanceMeters,
                loc.metadata().hoursOn(tripDate).state().name(),
                fullHours,
                hoursEvidence != null ? hoursEvidence.url() : null,
                hoursEvidence != null && hoursEvidence.verifiedAt() != null ? hoursEvidence.verifiedAt().toString() : null,
                durationEvidence != null ? durationEvidence.url() : null,
                durationEvidence != null && durationEvidence.verifiedAt() != null ? durationEvidence.verifiedAt().toString() : null,
                "© OpenStreetMap contributors; OSRM driving estimate",
                CONTRACT_VERSION,
                loc.metadata()
            ));
        }

        Totals totals = new Totals(
            dwellList.stream().mapToInt(Integer::intValue).sum(),
            waitList.stream().mapToInt(Integer::intValue).sum(),
            travelMinsList.stream().filter(Objects::nonNull).mapToInt(Integer::intValue).sum(),
            distanceMetersList.stream().filter(Objects::nonNull).mapToDouble(Double::doubleValue).sum(),
            orderedLocations.size()
        );

        String fingerprint = ItineraryFingerprint.compute(
            tripDate.toString(),
            startTime.toString(),
            endTime.toString(),
            criteria.startLocationId(),
            criteria.preferredCategoryId(),
            orderedIds,
            revisions,
            dwellList,
            waitList,
            travelMinsList,
            distanceMetersList
        );

        return new ScheduleComputationResult(items, totals, fingerprint);
    }

    private OsrmRoutingClient.Estimate route(
            List<OsrmRoutingClient.Point> points,
            AiRequestDeadline deadline) {
        try {
            return osrmRoutingClient.route(points, deadline);
        } catch (com.carrental.modules.ai.AiProviderCapacity.CapacityExceededException error) {
            throw new DomainException(
                org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,
                "Dịch vụ định tuyến đang bận xử lý yêu cầu khác; vui lòng thử lại."
            );
        }
    }

    /** RT-ITIN-P1A: says how many other places have no verified hours that day versus how many are closed. */
    private String closedVersusUnknown(List<PublicView> catalog, PublicView start, LocalDate date) {
        int unknown = 0, closed = 0;
        for (PublicView view : catalog) {
            if (view.id().equals(start.id()) || !effectiveIntervals(view.metadata(), date).isEmpty()) continue;
            if (view.metadata() == null || view.metadata().hoursOn(date).state() == State.UNKNOWN) unknown++;
            else closed++;
        }
        return "Ngày " + date + ": " + unknown + " địa điểm khác chưa có giờ mở cửa được kiểm chứng, " + closed + " địa điểm đóng cửa.";
    }

    public List<EffectiveInterval> effectiveIntervals(VisitMetadata metadata, LocalDate date) {
        if (metadata == null) return List.of();

        List<EffectiveInterval> list = new ArrayList<>();

        // 1. Kiểm tra ngày hôm trước có khung giờ qua đêm sang hôm nay (F03)
        LocalDate prevDate = date.minusDays(1);
        VisitMetadata.Hours prevHours = metadata.hoursOn(prevDate);
        if (prevHours.state() == State.INTERVALS && prevHours.intervals() != null) {
            for (Interval iv : prevHours.intervals()) {
                if (iv.nextDay()) {
                    int endMins = parseMinutes(iv.end());
                    if (endMins > 0) {
                        list.add(new EffectiveInterval(0, endMins));
                    }
                }
            }
        }

        // 2. Khung giờ của chính ngày date
        VisitMetadata.Hours todayHours = metadata.hoursOn(date);
        if (todayHours.state() == State.OPEN_24H) {
            list.add(new EffectiveInterval(0, 1440));
        } else if (todayHours.state() == State.INTERVALS && todayHours.intervals() != null) {
            for (Interval iv : todayHours.intervals()) {
                int start = parseMinutes(iv.start());
                int end = parseMinutes(iv.end()) + (iv.nextDay() ? 1440 : 0);
                list.add(new EffectiveInterval(start, end));
            }
        }

        return Collections.unmodifiableList(list);
    }

    private static int calculateWaitMinutes(LocalTime arrival, int dwell, List<EffectiveInterval> intervals) {
        if (intervals == null || intervals.isEmpty()) {
            return -1;
        }

        int arrivalMins = arrival.getHour() * 60 + arrival.getMinute();
        for (EffectiveInterval interval : intervals) {
            if (arrivalMins >= interval.startMinute() && arrivalMins < interval.endMinute()) {
                if (arrivalMins + dwell <= interval.endMinute()) {
                    return 0;
                }
            } else if (arrivalMins < interval.startMinute()) {
                if (interval.startMinute() + dwell <= interval.endMinute()) {
                    return interval.startMinute() - arrivalMins;
                }
            }
        }
        return -1;
    }

    private static String formatHoursDescription(List<EffectiveInterval> intervals) {
        if (intervals == null || intervals.isEmpty()) return "Đóng cửa / Không rõ";
        List<String> parts = new ArrayList<>();
        for (EffectiveInterval iv : intervals) {
            int sH = iv.startMinute() / 60;
            int sM = iv.startMinute() % 60;
            int eH = iv.endMinute() / 60;
            int eM = iv.endMinute() % 60;
            parts.add(String.format("%02d:%02d-%02d:%02d", sH, sM, eH, eM));
        }
        return String.join(", ", parts);
    }

    private static int parseMinutes(String time) {
        LocalTime t = LocalTime.parse(time);
        return t.getHour() * 60 + t.getMinute();
    }

    private static String canonicalMetadataString(VisitMetadata meta) {
        if (meta == null) return "NO_META";
        StringBuilder sb = new StringBuilder();
        sb.append("tz=").append(meta.timezone() != null ? meta.timezone() : "").append(";");
        sb.append("dur=").append(meta.durationMinutes() != null ? meta.durationMinutes() : "").append(";");

        sb.append("weekly=[");
        if (meta.weekly() != null) {
            for (DayOfWeek day : DayOfWeek.values()) {
                VisitMetadata.Hours h = meta.weekly().get(day);
                sb.append(day.name()).append(":");
                if (h != null) {
                    sb.append(h.state()).append(":");
                    if (h.intervals() != null) {
                        for (VisitMetadata.Interval iv : h.intervals()) {
                            sb.append(iv.start()).append("-").append(iv.end()).append("-").append(iv.nextDay()).append(",");
                        }
                    }
                }
                sb.append("|");
            }
        }
        sb.append("];");

        sb.append("exc=[");
        if (meta.exceptions() != null) {
            var sortedDates = new ArrayList<>(meta.exceptions().keySet());
            Collections.sort(sortedDates);
            for (LocalDate d : sortedDates) {
                VisitMetadata.Hours h = meta.exceptions().get(d);
                sb.append(d.toString()).append(":");
                if (h != null) {
                    sb.append(h.state()).append(":");
                    if (h.intervals() != null) {
                        for (VisitMetadata.Interval iv : h.intervals()) {
                            sb.append(iv.start()).append("-").append(iv.end()).append("-").append(iv.nextDay()).append(",");
                        }
                    }
                }
                sb.append("|");
            }
        }
        sb.append("];");

        sb.append("hoursEv=");
        if (meta.hoursEvidence() != null) {
            sb.append(meta.hoursEvidence().url() != null ? meta.hoursEvidence().url() : "").append("|")
              .append(meta.hoursEvidence().verifiedAt() != null ? meta.hoursEvidence().verifiedAt().toString() : "");
        }
        sb.append(";");

        sb.append("durEv=");
        if (meta.durationEvidence() != null) {
            sb.append(meta.durationEvidence().url() != null ? meta.durationEvidence().url() : "").append("|")
              .append(meta.durationEvidence().verifiedAt() != null ? meta.durationEvidence().verifiedAt().toString() : "");
        }
        sb.append(";");

        return sb.toString();
    }

    private static String computeRevision(PublicView view) {
        return CatalogRevision.of(
            view.id(),
            view.categoryId(),
            view.name(),
            view.latitude().toString(),
            view.longitude().toString(),
            canonicalMetadataString(view.metadata())
        );
    }

    private void validateRequest(ItineraryPreviewRequest request) {
        if (request == null) throw DomainException.bad("Dữ liệu yêu cầu không được để trống.");
        if (request.returnToBranch() && request.startBranchId() == null)
            throw DomainException.bad("Cần chọn chi nhánh xuất phát khi yêu cầu quay về chi nhánh.");
        if (request.startBranchId() != null && request.startBranchId().isBlank())
            throw DomainException.bad("Chi nhánh xuất phát không hợp lệ.");
        if (request.tripDate() == null) throw DomainException.bad("Ngày hành trình không được để trống.");
        if (request.startTime() == null || !request.startTime().matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw DomainException.bad("Giờ bắt đầu phải theo định dạng HH:mm.");
        if (request.endTime() == null || !request.endTime().matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw DomainException.bad("Giờ kết thúc phải theo định dạng HH:mm.");
        if (request.startLocationId() == null || request.startLocationId().isBlank())
            throw DomainException.bad("Điểm bắt đầu không được để trống.");
    }

    private ItineraryPreviewResponse needsData(CriteriaInfo criteria, List<String> notices) {
        return new ItineraryPreviewResponse(
            Status.NEEDS_DATA,
            criteria,
            List.of(),
            List.of(),
            null,
            null,
            notices
        );
    }

    private ItineraryPreviewResponse noFeasiblePlan(CriteriaInfo criteria, List<String> orderedIds, List<String> notices) {
        return new ItineraryPreviewResponse(
            Status.NO_FEASIBLE_PLAN,
            criteria,
            orderedIds,
            List.of(),
            null,
            null,
            notices
        );
    }

    private ItineraryPreviewResponse unavailable(CriteriaInfo criteria, List<String> orderedIds, List<String> notices) {
        return new ItineraryPreviewResponse(
            Status.UNAVAILABLE,
            criteria,
            orderedIds,
            List.of(),
            null,
            null,
            notices
        );
    }
}
