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
        /** ITIN-Q-2: every plan of this request must hold the 60-minute lunch break. */
        final boolean lunch;
        /** ITIN-Q-3A: sorted must-visit and left-out place IDs of this request (empty when none). */
        List<String> must = List.of();
        List<String> excluded = List.of();
        final Map<Pair, LegResult> memo = new HashMap<>();
        RouteContext(BranchService.Coordinates branch, boolean returnToBranch) {
            this(branch, returnToBranch, false);
        }
        RouteContext(BranchService.Coordinates branch, boolean returnToBranch, boolean lunch) {
            this.branch = branch;
            this.returnToBranch = returnToBranch;
            this.lunch = lunch;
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
            throw DomainException.bad("Ngày xuất phát không được ở trong quá khứ.");
        }
        if (request.tripDate().isAfter(today.plusDays(90))) {
            throw DomainException.bad("Ngày xuất phát chỉ được chọn trong vòng 90 ngày tới.");
        }

        LocalTime startTime = request.parsedStartTime();
        LocalTime endTime = request.parsedEndTime();
        if (!startTime.isBefore(endTime)) {
            throw DomainException.bad("Giờ bắt đầu phải trước giờ kết thúc.");
        }

        // ITIN-Q-2 (Q4, 17/12/2026): the window must be able to hold a break starting by 13:30.
        if (request.lunchBreak()) {
            int from = Math.max(parseMinutes(startTime.toString()), LUNCH_EARLIEST);
            if (from > LUNCH_LATEST || from + LUNCH_MINUTES > parseMinutes(endTime.toString())) {
                throw DomainException.bad("Khung giờ " + startTime + "–" + endTime + " không có chỗ cho " + LUNCH_MINUTES
                    + " phút nghỉ trưa bắt đầu trong 11:00–13:30. Hãy bắt đầu không muộn hơn 13:30 và kết thúc sau giờ nghỉ, hoặc bỏ chọn nghỉ trưa.");
            }
        }

        // Chặn giờ hôm nay đã qua (F03)
        if (request.tripDate().isEqual(today) && startTime.isBefore(nowVn.toLocalTime())) {
            throw DomainException.bad("Giờ bắt đầu trong ngày hôm nay phải ở tương lai.");
        }

        List<PublicView> catalog = locationService.activeCatalog(actor);
        final List<PublicView> activeCatalog = catalog;
        // ITIN-Q-3B: an empty start lets the backend pick it (autoStart below).
        boolean autoStart = request.startLocationId() == null || request.startLocationId().isBlank();
        PublicView startLocation = autoStart ? null : catalog.stream()
            .filter(l -> l.id().equals(request.startLocationId()))
            .findFirst()
            .orElseThrow(() -> DomainException.bad("Địa điểm bắt đầu không tồn tại trong danh mục hoạt động."));
        var branch = request.startBranchId() == null ? null : branchService.activeCoordinates(request.startBranchId());
        if (branch != null) {
            // C-ITIN-AREA: with a start branch the plan, its candidates and its suggestions stay in the branch's area.
            if (startLocation != null && !BranchArea.contains(branch, startLocation)) {
                throw DomainException.bad("Địa điểm bắt đầu '" + startLocation.name() + "' nằm ngoài khu vực tham quan của "
                    + branch.name() + " (cách chi nhánh quá " + (int) BranchArea.KM + " km đường chim bay). Hãy chọn một điểm gần chi nhánh.");
            }
            catalog = BranchArea.within(branch, catalog);
        }
        // ITIN-Q-3A: must-visit and left-out places, checked against the whole active catalog, then the branch area.
        var constraints = Constraints.of(request.mustVisitIds(), request.excludedIds(),
            startLocation == null ? null : startLocation.id(), activeCatalog, catalog, branch == null ? null : branch.name());
        if (!constraints.excluded().isEmpty()) {
            catalog = catalog.stream().filter(v -> !constraints.excluded().contains(v.id())).toList();
        }
        if (autoStart) {
            return autoStart(request, catalog, branch, constraints, startTime, endTime, deadline);
        }

        CriteriaInfo criteria = new CriteriaInfo(
            CONTRACT_VERSION,
            PLAN_VERSION,
            request.tripDate().toString(),
            request.startTime(),
            request.endTime(),
            startLocation.id(),
            startLocation.name(),
            request.preferredCategoryId()
        ).withConstraints(constraints.must(), constraints.excluded());

        RouteContext legs = new RouteContext(branch, request.returnToBranch(), request.lunchBreak());
        legs.must = constraints.must();
        legs.excluded = constraints.excluded();
        ItineraryPreviewResponse result = plan(criteria, catalog, startLocation, request.tripDate(), startTime, endTime,
            request.preferredCategoryId(), deadline, legs);
        ItineraryPreviewResponse outOfRegion = branchOutOfRegion(result, criteria, startLocation, legs);
        if (outOfRegion != null) return outOfRegion;
        // RT-ITIN-NOPLAN: suggestions only after the full search; an early stop (start closed that day) stays
        // free of routing calls (G6-R1).
        if (result.status() != Status.NO_FEASIBLE_PLAN || result.planSource() == null) {
            return result;
        }
        return result.withSuggestions(suggestions(criteria, catalog, startLocation, request.tripDate(), startTime,
            endTime, request.preferredCategoryId(), deadline, legs, Set.of()));
    }

    /** ITIN-Q-3B: at most this many starts are tried when the customer leaves the start empty. */
    static final int AUTO_START_TRIES = 3;

    /**
     * ITIN-Q-3B (17/12/2026): no start given. Up to {@link #AUTO_START_TRIES} starts ({@link #autoStartCandidates})
     * are each planned by the usual procedure, sharing one leg cache, and the best VALIDATED plan by the search's own
     * ranking is kept (ties: smaller ID list), so the result does not depend on the try order. A budget running low
     * stops further tries once one start has been tried. Without a plan the nearest start's answer is returned with
     * the starts tried; its suggestions never offer a start already tried.
     */
    private ItineraryPreviewResponse autoStart(ItineraryPreviewRequest request, List<PublicView> catalog,
            BranchService.Coordinates branch, Constraints constraints, LocalTime startTime, LocalTime endTime,
            AiRequestDeadline deadline) {
        LocalDate tripDate = request.tripDate();
        String preferred = request.preferredCategoryId();
        var starts = autoStartCandidates(catalog, branch, constraints.must(), tripDate);
        if (starts.isEmpty()) {
            var none = new CriteriaInfo(CONTRACT_VERSION, PLAN_VERSION, tripDate.toString(), request.startTime(),
                request.endTime(), null, null, preferred).withConstraints(constraints.must(), constraints.excluded());
            String area = branch == null ? "" : " trong khu vực của " + branch.name();
            // Review 17/12: no start left because of the customer's choices, or places known to be closed that day,
            // is no plan; only places without verified facts are a data gap.
            var others = catalog.stream().filter(v -> !constraints.must().contains(v.id())
                && !constraints.excluded().contains(v.id())).toList();
            if (others.isEmpty()) {
                return noFeasiblePlan(none, List.of(), List.of("Không còn địa điểm nào" + area
                    + " ngoài các điểm phải ghé và điểm bỏ qua để hệ thống chọn làm điểm đầu. Hãy bớt điểm bỏ qua hoặc chọn điểm đầu."));
            }
            boolean knownClosed = others.stream().anyMatch(v -> v.metadata() != null
                && v.metadata().durationMinutes() != null && v.metadata().durationMinutes() > 0
                && v.metadata().hoursOn(tripDate).state() != State.UNKNOWN);
            if (knownClosed) {
                return noFeasiblePlan(none, List.of(), List.of("Các địa điểm" + area + " có đủ dữ liệu đều đóng cửa vào ngày "
                    + tripDate + "; hệ thống không có điểm nào để chọn làm điểm đầu. Hãy đổi ngày."));
            }
            return needsData(none, List.of("Không có địa điểm nào" + area
                + " vừa có thời lượng tham quan vừa mở cửa (giờ đã kiểm chứng) vào ngày " + tripDate
                + " để hệ thống chọn làm điểm đầu. Hãy chọn điểm đầu hoặc đổi ngày."));
        }
        RouteContext legs = new RouteContext(branch, request.returnToBranch(), request.lunchBreak());
        legs.must = constraints.must();
        legs.excluded = constraints.excluded();
        var byId = new HashMap<String, PublicView>();
        for (PublicView v : catalog) byId.put(v.id(), v);
        var tried = new ArrayList<String>();
        var results = new ArrayList<ItineraryPreviewResponse>();
        ItineraryPreviewResponse best = null;
        int[] bestKey = null;
        String stopped = null; // why the tries ended early, said with a plan already in hand (review 17/12)
        for (PublicView start : starts) {
            if (!tried.isEmpty() && budgetLowOrOver(deadline)) { stopped = "hết thời gian xử lý"; break; }
            ItineraryPreviewResponse r;
            try {
                r = plan(criteria(tripDate, startTime, endTime, start, preferred)
                    .withConstraints(legs.must, legs.excluded), catalog, start, tripDate, startTime, endTime,
                    preferred, deadline, legs);
            } catch (AiRequestDeadline.DeadlineExceededException stop) {
                if (best == null) throw stop;
                stopped = "hết thời gian xử lý";
                break;
            } catch (DomainException stop) {
                if (best == null) throw stop;
                stopped = "dịch vụ định tuyến đang quá tải";
                break;
            }
            if (r.status() == Status.UNAVAILABLE) {
                if (best == null) return r.withCriteriaAndNotices(r.criteria().withAutoStart(List.of(start.id())), r.notices());
                stopped = "dịch vụ định tuyến không trả lời";
                break;
            }
            tried.add(start.id());
            results.add(r);
            if (r.status() == Status.VALIDATED) {
                var chain = r.orderedLocationIds().stream().map(byId::get).toList();
                int[] key = rankKey(chain, rankingTotals(r.totals(), r.lunchBreak(), r.branchJourney()), preferred);
                if (best == null || compareCandidates(key, r.orderedLocationIds(), bestKey, best.orderedLocationIds()) < 0) {
                    best = r;
                    bestKey = key;
                }
            }
        }
        if (best != null) {
            var notices = new ArrayList<String>(best.notices());
            if (stopped != null) notices.add("Hệ thống chỉ thử được " + tried.size() + "/" + starts.size()
                + " điểm đầu (" + stopped + "); lịch này là lịch tốt nhất trong các điểm đã thử.");
            return best.withCriteriaAndNotices(best.criteria().withAutoStart(tried), notices);
        }
        // No plan: the first start whose answer is not a data gap explains it; all data gaps keep the first one.
        int at = 0;
        while (at < results.size() - 1 && results.get(at).status() == Status.NEEDS_DATA) at++;
        ItineraryPreviewResponse first = results.get(at);
        PublicView firstStart = byId.get(tried.get(at));
        String names = tried.stream().map(id -> byId.get(id).name()).collect(java.util.stream.Collectors.joining(", "));
        var notices = new ArrayList<String>();
        notices.add("Hệ thống đã thử " + tried.size() + " điểm đầu (" + names + "); không điểm nào có lịch khả thi.");
        ItineraryPreviewResponse outOfRegion = at == 0 ? branchOutOfRegion(first, first.criteria(), firstStart, legs) : null;
        ItineraryPreviewResponse out = outOfRegion != null ? outOfRegion : first;
        notices.addAll(out.notices());
        out = out.withCriteriaAndNotices(out.criteria().withAutoStart(tried), notices);
        if (outOfRegion != null || out.status() != Status.NO_FEASIBLE_PLAN || out.planSource() == null) return out;
        return out.withSuggestions(suggestions(first.criteria(), catalog, firstStart, tripDate, startTime, endTime,
            preferred, deadline, legs, new HashSet<>(tried)));
    }

    /**
     * ITIN-Q-3B: starts to try, at most {@link #AUTO_START_TRIES}: places with a visit duration that are open that
     * day, never a must-visit place (left-out places are already gone). With a branch: nearest to the branch first
     * (straight line). Without: most other such places within {@link BranchArea#KM} km first (the densest cluster),
     * then nearest to the first must-visit place by ID, if any. Ties by ID.
     */
    List<PublicView> autoStartCandidates(List<PublicView> catalog, BranchService.Coordinates branch,
            List<String> must, LocalDate tripDate) {
        var usable = catalog.stream().filter(v -> v.metadata() != null && v.metadata().durationMinutes() != null
            && v.metadata().durationMinutes() > 0 && !effectiveIntervals(v.metadata(), tripDate).isEmpty()).toList();
        Comparator<PublicView> order;
        if (branch != null) {
            order = Comparator.comparingDouble((PublicView v) -> BranchArea.km(branch, v));
        } else {
            PublicView anchor = must.isEmpty() ? null
                : catalog.stream().filter(v -> v.id().equals(must.get(0))).findFirst().orElse(null);
            var near = new HashMap<String, Integer>();
            for (PublicView v : usable) {
                int n = 0;
                for (PublicView w : usable)
                    if (w != v && ItineraryCandidateSelector.metersFromStart(v, w) <= BranchArea.KM * 1000) n++;
                near.put(v.id(), n);
            }
            order = Comparator.comparingInt((PublicView v) -> -near.get(v.id()))
                .thenComparingDouble(v -> anchor == null ? 0 : ItineraryCandidateSelector.metersFromStart(anchor, v));
        }
        return usable.stream().filter(v -> !must.contains(v.id()))
            .sorted(order.thenComparing(PublicView::id)).limit(AUTO_START_TRIES).toList();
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

        // ITIN-Q-3A: a must-visit place without verified facts is a data gap; one closed that day leaves no plan.
        for (String id : legs.must) {
            PublicView must = catalog.stream().filter(v -> v.id().equals(id)).findFirst().orElse(null);
            if (must == null) continue; // checked by the request; a suggestion keeps the same catalog
            if (must.metadata() == null || must.metadata().durationMinutes() == null || must.metadata().durationMinutes() <= 0) {
                return needsData(criteria, List.of("Điểm phải ghé '" + must.name()
                    + "' thiếu thông tin lịch trình hoặc thời lượng tham quan được kiểm chứng."));
            }
            if (effectiveIntervals(must.metadata(), tripDate).isEmpty()) {
                if (must.metadata().hoursOn(tripDate).state() == State.UNKNOWN) {
                    return needsData(criteria, List.of("Điểm phải ghé '" + must.name()
                        + "' chưa có giờ mở cửa được kiểm chứng cho ngày " + tripDate + "."));
                }
                return noFeasiblePlan(criteria, List.of(startLocation.id(), must.id()),
                    List.of("Điểm phải ghé '" + must.name() + "' đóng cửa vào ngày " + tripDate + "."));
            }
        }

        // Tập ứng viên hữu hạn, không phụ thuộc thứ tự/tên catalog: điểm đầu, điểm phải ghé, rồi loại ưu tiên, rồi gần điểm đầu (đường chim bay), rồi ID (G6.2, ITIN-Q-1, ITIN-Q-3A)
        ItineraryCandidateSelector.Selection selection = ItineraryCandidateSelector.select(
            catalog, startLocation, preferredCategoryId,
            view -> !effectiveIntervals(view.metadata(), tripDate).isEmpty(), legs.must);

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
    static final int MAX_MUST_VISIT = 2, MAX_EXCLUDED = 20;

    private static int missingMust(RouteContext legs, List<PublicView> chain) {
        int missing = 0;
        for (String id : legs.must) if (chain.stream().noneMatch(v -> v.id().equals(id))) missing++;
        return missing;
    }

    /**
     * ITIN-Q-3A (17/12/2026): the customer's must-visit (at most 2) and left-out (at most 20) places, sorted. Wrong
     * lists are a 400; with a catalog the IDs must be active, and a must-visit place must lie in the branch area.
     */
    record Constraints(List<String> must, List<String> excluded) {
        static Constraints of(List<String> must, List<String> excluded, String startId, List<PublicView> active,
                List<PublicView> area, String branchName) {
            var m = clean(must, "phải ghé");
            var x = clean(excluded, "bỏ qua");
            if (m.size() > MAX_MUST_VISIT) throw DomainException.bad("Chỉ chọn tối đa " + MAX_MUST_VISIT + " điểm phải ghé.");
            if (x.size() > MAX_EXCLUDED) throw DomainException.bad("Chỉ chọn tối đa " + MAX_EXCLUDED + " điểm bỏ qua.");
            if (startId != null && (m.contains(startId) || x.contains(startId)))
                throw DomainException.bad("Không chọn điểm đầu làm điểm phải ghé hoặc bỏ qua; điểm đầu luôn có trong hành trình.");
            for (String id : m) if (x.contains(id))
                throw DomainException.bad("Một địa điểm không thể vừa phải ghé vừa bỏ qua.");
            if (active != null) {
                var ids = active.stream().map(PublicView::id).collect(java.util.stream.Collectors.toSet());
                for (String id : concat(m, x)) if (!ids.contains(id))
                    throw DomainException.bad("Địa điểm đã chọn không có trong danh mục hoạt động; hãy tải lại danh sách địa điểm.");
                var inArea = area.stream().map(PublicView::id).collect(java.util.stream.Collectors.toSet());
                for (String id : m) if (!inArea.contains(id)) {
                    String name = active.stream().filter(v -> v.id().equals(id)).findFirst().map(PublicView::name).orElse(id);
                    throw DomainException.bad("Điểm phải ghé '" + name + "' nằm ngoài khu vực tham quan của " + branchName
                        + " (cách chi nhánh quá " + (int) BranchArea.KM + " km đường chim bay).");
                }
            }
            return new Constraints(m, x);
        }

        private static List<String> clean(List<String> ids, String label) {
            if (ids == null) return List.of();
            var out = new TreeSet<String>();
            for (String id : ids) {
                if (id == null || id.isBlank()) throw DomainException.bad("Danh sách điểm " + label + " có phần tử trống.");
                if (!out.add(id.strip())) throw DomainException.bad("Danh sách điểm " + label + " có địa điểm trùng.");
            }
            return List.copyOf(out);
        }

        private static List<String> concat(List<String> a, List<String> b) {
            var all = new ArrayList<String>(a); all.addAll(b); return all;
        }
    }

    private static final class SearchState {
        final RouteContext legs;
        SearchState(RouteContext legs) { this.legs = legs; }
        List<PublicView> best;
        int[] bestKey;
        int examined;
        /** First order rejected as infeasible (candidates in selection order: category, distance from the start, ID): its reason explains a NO_FEASIBLE_PLAN. */
        ItineraryPreviewResponse firstFailure;
        ItineraryPreviewResponse unavailable;
        /**
         * RT-ITIN-NOPLAN: why each 2-stop order failed. Every longer order extends one of them, so when no order
         * fits these reasons explain the whole search. startFailure: the start alone does not fit.
         */
        final Map<Failure, List<String>> pairFailures = new EnumMap<>(Failure.class);
        Failure startFailure;
        /** ITIN-Q-3A: some order fitted but left out a must-visit place. */
        boolean feasibleWithoutMust;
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
            if (!legs.must.isEmpty()) {
                notices.add("Không có thứ tự khả thi chứa đủ các điểm phải ghé: " + candidates.stream()
                    .filter(v -> legs.must.contains(v.id())).map(PublicView::name).collect(java.util.stream.Collectors.joining(", "))
                    + (state.feasibleWithoutMust ? " (có thứ tự khả thi nếu bỏ bớt điểm phải ghé)." : "."));
            }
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
        ).withBranchJourney(chosen.branchJourney).withLunchBreak(chosen.lunch);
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
            // ITIN-Q-3A: an order that can no longer take every must-visit place within the stop limit, nor any
            // extension of it, is not examined. A missing must-visit place never stops an order from growing.
            int missing = missingMust(state.legs, chain);
            if (chain.size() + missing > MAX_STOPS) {
                prefix.remove(prefix.size() - 1);
                continue;
            }
            state.examined++;
            ScheduleComputationResult result = computePrefix(criteria, chain, tripDate, startTime, endTime, deadline, state.legs);
            if (result.errorResponse == null) {
                ScheduleComputationResult complete = finishAtBranch(result, criteria, chain, endTime, deadline, state.legs);
                if (complete.errorResponse == null) {
                    Totals ranking = rankingTotals(complete.totals, complete.lunch, complete.branchJourney);
                    if (missing == 0) consider(state, chain, ranking, preferredCategoryId);
                    else state.feasibleWithoutMust = true;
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

    /** Start of the notice for a start branch with no drive to the start location; the frontend keys its hint on it. */
    static final String BRANCH_OUT_OF_REGION_PREFIX = "Không có đường lái xe từ trạm ";

    /**
     * DEMO-H1: when the search found no plan and the already-routed outbound leg (branch to start location) has no
     * route, the branch is outside the region with sightseeing data. Say so first instead of listing per-location
     * exclusions, and skip suggestions, which could not reach the start either. No extra routing call is made.
     */
    private ItineraryPreviewResponse branchOutOfRegion(ItineraryPreviewResponse result, CriteriaInfo criteria,
            PublicView startLocation, RouteContext legs) {
        if (legs.branch == null || result.status() != Status.NO_FEASIBLE_PLAN) return null;
        LegResult outbound = legs.memo.get(new Pair(legs.branchEndpoint(), Endpoint.location(startLocation)));
        if (outbound == null || outbound.status() != OsrmRoutingClient.Status.NO_ROUTE) return null;
        return noFeasiblePlan(criteria, List.of(startLocation.id()), List.of(BRANCH_OUT_OF_REGION_PREFIX
            + legs.branch.name() + " tới " + startLocation.name()
            + ": trạm nằm ngoài vùng có dữ liệu tham quan hiện tại. Hãy chọn trạm gần các điểm tham quan hoặc bỏ chọn trạm."));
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

    /** Totals used for ranking: lunch idle time counts as waiting; with a branch, travel includes the branch legs. */
    private static Totals rankingTotals(Totals totals, LunchBreak lunch, BranchJourney journey) {
        Totals ranking = totals;
        if (lunch != null) ranking = new Totals(ranking.totalDwellMinutes(),
            ranking.totalWaitMinutes() + lunch.idleMinutes(), ranking.totalTravelMinutes(),
            ranking.totalDistanceMeters(), ranking.locationCount());
        if (journey != null) ranking = new Totals(ranking.totalDwellMinutes(),
            ranking.totalWaitMinutes(), journey.totalTravelMinutes(),
            journey.totalDistanceKm() * 1000, ranking.locationCount());
        return ranking;
    }

    /** Ranking key: more preferred-category stops, then more stops, then less travel+wait (ties: smaller ID list). */
    private static int[] rankKey(List<PublicView> chain, Totals totals, String preferredCategoryId) {
        boolean preference = preferredCategoryId != null && !preferredCategoryId.isBlank();
        int preferred = preference ? (int) chain.stream().filter(v -> preferredCategoryId.equals(v.categoryId())).count() : 0;
        return new int[]{-preferred, -chain.size(), totals.totalTravelMinutes() + totals.totalWaitMinutes()};
    }

    /** Ranking: more preferred-category stops, then more stops, then less travel+wait, then smaller ID list. */
    private static void consider(SearchState state, List<PublicView> chain, Totals totals, String preferredCategoryId) {
        int[] key = rankKey(chain, totals, preferredCategoryId);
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
                case LUNCH -> LUNCH_REASON;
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
            case LUNCH -> LUNCH_REASON;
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
            AiRequestDeadline deadline, RouteContext legs, Set<String> skipStarts) {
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
                    var r = plan(criteria(tripDate, ns, ne, start, preferredCategoryId).withConstraints(legs.must, legs.excluded), catalog, start, tripDate, ns, ne,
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
                view -> !effectiveIntervals(view.metadata(), tripDate).isEmpty(), legs.must).candidates();
            int tries = 0, found = 0;
            for (PublicView alt : others.subList(1, others.size())) {
                if (legs.must.contains(alt.id())) continue; // ITIN-Q-3A: a must-visit place is never the start
                if (skipStarts.contains(alt.id())) continue; // ITIN-Q-3B: already tried as an automatic start
                if (tries++ >= MAX_START_TRIES || found >= MAX_START_SUGGESTIONS || budgetLow(deadline)) break;
                var r = plan(criteria(tripDate, startTime, endTime, alt, preferredCategoryId).withConstraints(legs.must, legs.excluded), catalog, alt, tripDate,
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

    /** Like {@link #budgetLow} but a budget already spent is low too, instead of an exception. */
    private static boolean budgetLowOrOver(AiRequestDeadline deadline) {
        try {
            return budgetLow(deadline);
        } catch (AiRequestDeadline.DeadlineExceededException spent) {
            return true;
        }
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
            preferredCategoryId, orderedLocationIds, expectedFingerprint, List.of(), List.of(),
            AiRequestDeadline.start(AiRequestDeadline.Operation.ITINERARY_SAVE));
    }

    /** ITIN-Q-3A: save with the preview's must-visit and left-out places. */
    public VerifiedSchedule revalidateOrderedLocations(Actor actor, LocalDate tripDate, String startTimeStr,
            String endTimeStr, String startLocationId, String preferredCategoryId, List<String> orderedLocationIds,
            String expectedFingerprint, List<String> mustVisitIds, List<String> excludedIds) {
        return revalidateOrderedLocations(actor, tripDate, startTimeStr, endTimeStr, startLocationId,
            preferredCategoryId, orderedLocationIds, expectedFingerprint, mustVisitIds, excludedIds,
            AiRequestDeadline.start(AiRequestDeadline.Operation.ITINERARY_SAVE));
    }

    public VerifiedSchedule revalidateOrderedLocations(Actor actor, LocalDate tripDate, String startTimeStr,
            String endTimeStr, String startLocationId, String preferredCategoryId, List<String> orderedLocationIds,
            String expectedFingerprint, AiRequestDeadline deadline) {
        return revalidateOrderedLocations(actor, tripDate, startTimeStr, endTimeStr, startLocationId,
            preferredCategoryId, orderedLocationIds, expectedFingerprint, List.of(), List.of(), deadline);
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
            List<String> mustVisitIds,
            List<String> excludedIds,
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
        // ITIN-Q-3A: the saved order must still hold every must-visit place and no left-out one.
        var constraints = Constraints.of(mustVisitIds, excludedIds, startLocationId, null, null, null);
        if (!orderedLocationIds.containsAll(constraints.must())) {
            throw DomainException.bad("Thứ tự lưu thiếu điểm phải ghé đã chọn khi xem trước.");
        }
        if (orderedLocationIds.stream().anyMatch(constraints.excluded()::contains)) {
            throw DomainException.bad("Thứ tự lưu chứa điểm đã chọn bỏ qua khi xem trước.");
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
            throw DomainException.bad("Ngày xuất phát không được ở trong quá khứ.");
        }
        if (tripDate.isAfter(today.plusDays(90))) {
            throw DomainException.bad("Ngày xuất phát chỉ được chọn trong vòng 90 ngày tới.");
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
        ).withConstraints(constraints.must(), constraints.excluded());

        var saveRoutes = new RouteContext(null, false);
        saveRoutes.must = constraints.must();
        saveRoutes.excluded = constraints.excluded();
        ScheduleComputationResult scheduleResult = computeSchedule(
            criteria, orderedLocations, tripDate, startTime, endTime, deadline, saveRoutes);
        if (scheduleResult.errorResponse != null) {
            throw DomainException.conflict("Lịch trình không còn khả thi dựa trên thông tin hiện hành: "
                + String.join("; ", scheduleResult.errorResponse.notices()));
        }

        if (expectedFingerprint == null || !expectedFingerprint.equals(scheduleResult.fingerprint)) {
            throw DomainException.conflict("Dữ liệu hành trình hoặc thông tin địa điểm đã thay đổi so với lúc lập kế hoạch. Vui lòng bấm 'Lập lịch' để cập nhật lại trước khi lưu.");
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
        /** ITIN-Q-2: the placed lunch break, or null. */
        LunchBreak lunch;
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

        /** When the stops are done: the last departure, or the end of a break taken after the last stop. */
        String endOfVisits() {
            if (lunch != null && lunch.afterStops() == items.size()) return lunch.end();
            return items.getLast().departure();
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
        if (result.errorResponse == null && (!legs.must.isEmpty() || !legs.excluded.isEmpty())) {
            // ITIN-Q-3A: the constraints are part of what was checked; a save without them does not match.
            var signed = new ScheduleComputationResult(result.items, result.totals, CatalogRevision.of(result.fingerprint,
                "must=" + String.join(",", legs.must), "excluded=" + String.join(",", legs.excluded)));
            signed.branchJourney = result.branchJourney;
            signed.lunch = result.lunch;
            result = signed;
        }
        if (result.errorResponse == null && result.branchJourney != null) {
            var signed = new ScheduleComputationResult(result.items, result.totals,
                "preview-branch:" + CatalogRevision.of(result.fingerprint, startTime.toString(),
                    legs.branch.toString(), Boolean.toString(legs.returnToBranch), result.branchJourney.toString()));
            signed.branchJourney = result.branchJourney;
            signed.lunch = result.lunch;
            result = signed;
        }
        if (result.errorResponse == null && result.lunch != null) {
            // ITIN-Q-2: a lunch plan is preview only; its fingerprint can never match a plain save.
            var signed = new ScheduleComputationResult(result.items, result.totals,
                "preview-lunch:" + CatalogRevision.of(result.fingerprint, result.lunch.toString()));
            signed.branchJourney = result.branchJourney;
            signed.lunch = result.lunch;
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
        LegSource legSource = i -> memoLeg(routes, locations.get(i), locations.get(i + 1), deadline);
        var result = routes.lunch ? withLunch(criteria, locations, date, arrival, end, legSource)
            : scheduleWith(criteria, locations, date, arrival, end, legSource, NO_LUNCH);
        if (result.errorResponse == null && outbound != null) {
            // Branch previews cannot be replayed as a location-only save even if branch fields are stripped.
            var lunch = result.lunch;
            result = new ScheduleComputationResult(result.items, result.totals, "preview-branch:" + result.fingerprint);
            result.lunch = lunch;
            result.branchJourney = new BranchJourney(outbound, null,
                result.totals.totalTravelMinutes() + outbound.travelMinutes(),
                result.totals.totalDistanceMeters() / 1000.0 + outbound.distanceKm(), result.endOfVisits());
        }
        return result;
    }

    static final int LUNCH_MINUTES = 60, LUNCH_EARLIEST = 11 * 60, LUNCH_LATEST = 13 * 60 + 30;
    static final String LUNCH_REASON = "không xếp được nghỉ trưa 60 phút bắt đầu trong 11:00–13:30";
    private static final int NO_LUNCH = -1;

    /**
     * ITIN-Q-2: tries the break at every position of this order (0 = before the first visit, n = after the last) and
     * keeps the one whose visits end earliest, the earlier position on a tie. Legs are the same pairs, so no extra
     * routing. If the order fails even without a break, that failure stands; otherwise the break is the reason.
     */
    private ScheduleComputationResult withLunch(CriteriaInfo criteria, List<PublicView> locations, LocalDate date,
            LocalTime start, LocalTime end, LegSource legs) {
        ScheduleComputationResult best = null;
        for (int after = 0; after <= locations.size(); after++) {
            var placed = scheduleWith(criteria, locations, date, start, end, legs, after);
            if (placed.errorResponse != null) {
                if (placed.errorResponse.status() == Status.UNAVAILABLE) return placed;
                continue;
            }
            if (best == null || parseMinutes(placed.endOfVisits()) < parseMinutes(best.endOfVisits())) best = placed;
        }
        if (best != null) return best;
        var plain = scheduleWith(criteria, locations, date, start, end, legs, NO_LUNCH);
        if (plain.errorResponse != null) return plain;
        // The search only extends prefixes that held a break, so the stop just added is what broke it: for the start
        // alone that is the start itself, otherwise the last stop (never the start, which held a break on its own).
        return lunchMissed(criteria, ids(locations), locations.size() - 1);
    }

    /** The break starting when the traveller is free, or at 11:00 if earlier; null if that is after 13:30. */
    private static LunchBreak placeLunch(int freeMinutes, int afterStops) {
        int begin = Math.max(freeMinutes, LUNCH_EARLIEST);
        if (begin > LUNCH_LATEST) return null;
        return new LunchBreak(afterStops, hhmm(begin), hhmm(begin + LUNCH_MINUTES), LUNCH_MINUTES, begin - freeMinutes);
    }

    private static String hhmm(int minutes) { return LocalTime.of(minutes / 60, minutes % 60).toString(); }

    private ScheduleComputationResult finishAtBranch(ScheduleComputationResult prefix, CriteriaInfo criteria,
            List<PublicView> locations, LocalTime end, AiRequestDeadline deadline, RouteContext routes) {
        if (prefix.errorResponse != null || !routes.returnToBranch) return prefix;
        var leg = memoLeg(routes, Endpoint.location(locations.getLast()), routes.branchEndpoint(), deadline);
        var error = branchLegError(leg, criteria, locations);
        if (error != null) return error;
        BranchLeg inbound = branchLeg(routes.branch, leg.leg());
        int finish = parseMinutes(prefix.endOfVisits()) + inbound.travelMinutes();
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
    enum Failure { PAST_END, CLOSED_ON_ARRIVAL, NO_ROUTE, PAST_MIDNIGHT, LUNCH }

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
            LegSource legSource,
            int lunchAfter) {
        List<String> orderedIds = orderedLocations.stream().map(PublicView::id).toList();
        LocalTime current = startTime;
        LunchBreak lunch = null;
        if (lunchAfter == 0) {
            lunch = placeLunch(parseMinutes(startTime.toString()), 0);
            if (lunch == null) return lunchMissed(criteria, orderedIds, 0);
            current = LocalTime.parse(lunch.end());
        }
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

            int leaveMins = departureMins;
            if (lunchAfter == i + 1) {
                lunch = placeLunch(departureMins, i + 1);
                if (lunch == null) return lunchMissed(criteria, orderedIds, i);
                leaveMins = parseMinutes(lunch.end());
                if (i == orderedLocations.size() - 1 && leaveMins > parseMinutes(endTime.toString())) {
                    return lunchMissed(criteria, orderedIds, i);
                }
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
                int nextArrivalMins = leaveMins + travelMinutes;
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

        var result = new ScheduleComputationResult(items, totals, fingerprint);
        result.lunch = lunch;
        return result;
    }

    private ScheduleComputationResult lunchMissed(CriteriaInfo criteria, List<String> orderedIds, int stop) {
        return new ScheduleComputationResult(noFeasiblePlan(criteria, orderedIds,
            List.of("Không xếp được nghỉ trưa " + LUNCH_MINUTES + " phút bắt đầu trong 11:00–13:30 cho thứ tự này.")),
            Failure.LUNCH, stop);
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
        if (request.tripDate() == null) throw DomainException.bad("Ngày xuất phát không được để trống.");
        if (request.startTime() == null || !request.startTime().matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw DomainException.bad("Giờ bắt đầu phải theo định dạng HH:mm.");
        if (request.endTime() == null || !request.endTime().matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"))
            throw DomainException.bad("Giờ kết thúc phải theo định dạng HH:mm.");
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
