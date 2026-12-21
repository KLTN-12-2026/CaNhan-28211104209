package com.carrental.modules.ai.routing;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.location.service.LocationService;
import com.carrental.modules.location.service.VisitMetadata;
import com.carrental.security.Actor;
import com.carrental.security.VerifiedEmailGuard;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * B3 (02/12/2026): driving route between the pickup and return branches of a trip, catalog places near that route
 * and a recomputed route through the places the customer ticks. Suggestions only; nothing is saved or booked.
 * Every distance/time comes from the local OSRM graph; without a verified route nothing is invented.
 * RT-TRIPMAP (03/12/2026): each place also carries its weekly opening hours and their source; with a departure time
 * the customer gives (bookings keep a pickup date, not a clock time, so none is assumed) the plan shows the arrival time if driven straight from the
 * pickup branch and, for chosen stops, a timetable of OSRM driving legs plus the curated visit time. Nothing waits for
 * an opening and nothing is guessed when a visit time is missing.
 */
@Service
public class TripRouteService {
    public static final int MAX_CANDIDATES = 10;
    public static final int MAX_STOPS = 6;

    public record Request(String bookingId, String pickupBranchId, String returnBranchId, LocalDate date, List<String> stopIds,
                          String departureTime) {
        public Request(String bookingId, String pickupBranchId, String returnBranchId, LocalDate date, List<String> stopIds) {
            this(bookingId, pickupBranchId, returnBranchId, date, stopIds, null);
        }
    }
    public record End(String branchId, String name, double latitude, double longitude) {}
    /** A local date and time (Asia/Ho_Chi_Minh), time as HH:mm. */
    public record Moment(LocalDate date, String time) {}
    /** Arrival at a place and whether it is open then; opensAt is set only for OPENS_LATER. */
    public record Arrival(LocalDate date, String time, VisitMetadata.Availability availability, String opensAt) {}
    public record Candidate(String locationId, String name, String categoryName, double latitude, double longitude,
                            double offRouteKm, double alongRouteKm, OsrmRoutingClient.Status detourStatus,
                            Double detourMeters, Double detourSeconds, VisitMetadata.Hours hoursOnDate,
                            Map<DayOfWeek, VisitMetadata.Hours> weeklyHours, VisitMetadata.Evidence hoursEvidence,
                            Integer visitMinutes, Arrival arrival) {}
    /** A chosen stop in route order; arrival/leave are null once an earlier stop has no visit time. */
    public record ScheduleStop(String locationId, String name, Arrival arrival, Integer visitMinutes, Moment leave) {}
    public record Plan(String mode, OsrmRoutingClient.Status status, End pickup, End destination, LocalDate date,
                       Double mainDistanceMeters, Double mainDurationSeconds, double corridorKm,
                       List<Candidate> candidates, List<String> stopIds,
                       Double distanceMeters, Double durationSeconds, List<OsrmRoutingClient.Point> path,
                       String googleMapsUrl, String attribution, String note,
                       Moment departure, List<ScheduleStop> schedule, Moment destinationArrival, String scheduleNote) {}

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final BookingService bookings;
    private final BranchService branches;
    private final LocationService locations;
    private final OsrmRoutingClient routing;
    private final boolean enabled;
    private final double corridorKm;
    private final double loopRadiusKm;
    private final AiDiagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Autowired private VerifiedEmailGuard emailVerification;

    public TripRouteService(BookingService bookings, BranchService branches, LocationService locations, OsrmRoutingClient routing,
                            @Value("${app.ai-routing-enabled:false}") boolean enabled,
                            @Value("${app.trip-route.corridor-km:5}") double corridorKm,
                            @Value("${app.trip-route.loop-radius-km:15}") double loopRadiusKm,
                            AiDiagnostics diagnostics) {
        if (!(corridorKm > 0 && corridorKm <= 50) || !(loopRadiusKm > 0 && loopRadiusKm <= 100))
            throw new IllegalArgumentException("Bán kính gợi ý lộ trình không hợp lệ.");
        this.bookings = bookings; this.branches = branches; this.locations = locations; this.routing = routing;
        this.enabled = enabled; this.corridorKm = corridorKm; this.loopRadiusKm = loopRadiusKm; this.diagnostics = diagnostics;
    }

    public Plan suggest(Actor actor, Request request) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(actor);
        actor.require("USER");
        AiRequestDeadline deadline = AiRequestDeadline.start(Duration.ofSeconds(30), AiRequestDeadline.Operation.ROUTE_PREVIEW);
        if (!enabled) {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.OSRM, "NOT_PINNED", AiDiagnostics.Cause.DISABLED, deadline.elapsedNanos());
            throw new DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Tính năng xem tuyến chưa được bật.");
        }
        if (request == null) throw DomainException.bad("Thiếu thông tin chuyến đi.");
        List<String> stopIds = stops(request.stopIds());

        String pickupId, returnId; LocalDate date; LocalTime departureTime;
        if (request.bookingId() != null && !request.bookingId().isBlank()) {
            if (request.pickupBranchId() != null || request.returnBranchId() != null || request.date() != null)
                throw DomainException.bad("Chọn theo đơn thuê hoặc theo chi nhánh và ngày, không trộn hai cách.");
            departureTime = departureTime(request.departureTime());
            var ends = bookings.tripEnds(actor, request.bookingId().strip());
            pickupId = ends.pickupBranchId(); returnId = ends.returnBranchId(); date = ends.pickupDate();
        } else {
            if (blank(request.pickupBranchId()) || blank(request.returnBranchId()) || request.date() == null)
                throw DomainException.bad("Cần chi nhánh nhận, chi nhánh trả và ngày đi.");
            departureTime = departureTime(request.departureTime());
            pickupId = request.pickupBranchId().strip(); returnId = request.returnBranchId().strip(); date = request.date();
            requireActive(pickupId); requireActive(returnId);
        }
        LocalDateTime departure = departureTime == null ? null : date.atTime(departureTime);
        End pickup = end(pickupId), destination = end(returnId);
        boolean loop = pickup.branchId().equals(destination.branchId());
        var catalog = locations.activeCatalog(actor);
        try {
            var facts = new HashMap<String, VisitMetadata>();
            catalog.forEach(item -> { if (item.metadata() != null) facts.put(item.id(), item.metadata()); });
            var trip = new Trip(date, departure, facts);
            return loop ? loop(pickup, trip, catalog, stopIds, deadline) : oneWay(pickup, destination, trip, catalog, stopIds, deadline);
        } catch (AiProviderCapacity.CapacityExceededException error) {
            throw new DomainException(HttpStatus.TOO_MANY_REQUESTS, "Đang xử lý nhiều tuyến; vui lòng thử lại.");
        }
    }

    /** P7b: at most this many catalog places are listed along a route in the chat. */
    public static final int MAX_ALONG = 5;

    public enum AlongStatus { VERIFIED, NO_ROUTE, UNAVAILABLE }
    /** A catalog place near the route, with the extra driving OSRM estimates for a detour through it. */
    public record AlongPlace(String locationId, String name, String categoryName, double alongRouteKm, double detourMeters) {}
    public record AlongRoute(AlongStatus status, End pickup, End destination, double corridorKm, List<AlongPlace> places,
                             String attribution) {}

    /**
     * P7b (chat): up to {@link #MAX_ALONG} ACTIVE catalog places near the driving route between two different ACTIVE
     * branches, spread along the route, each kept only when OSRM verified a detour through it; no date, no opening hours.
     * Throws when routing is off, the user may not use it, or a branch is closed or has no coordinates.
     */
    public AlongRoute placesAlong(Actor actor, String pickupId, String returnId, AiRequestDeadline deadline) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(actor);
        actor.require("USER");
        if (!enabled) throw new DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Tính năng xem tuyến chưa được bật.");
        if (blank(pickupId) || blank(returnId) || pickupId.strip().equals(returnId.strip()))
            throw DomainException.bad("Cần hai chi nhánh khác nhau.");
        requireActive(pickupId.strip()); requireActive(returnId.strip());
        End a = end(pickupId.strip()), b = end(returnId.strip());
        var catalog = locations.activeCatalog(actor);
        try {
            var main = routing.routeWithPath(List.of(point(a), point(b)), deadline);
            var estimate = main.estimate();
            if (estimate.status() != OsrmRoutingClient.Status.VERIFIED)
                return new AlongRoute(estimate.status() == OsrmRoutingClient.Status.NO_ROUTE ? AlongStatus.NO_ROUTE : AlongStatus.UNAVAILABLE,
                    a, b, corridorKm, List.of(), estimate.attribution());
            var near = new ArrayList<Near>();
            double length = 0;
            for (int i = 0; i + 1 < main.path().size(); i++) length += haversineKm(main.path().get(i), main.path().get(i + 1));
            for (var item : catalog) {
                var p = new OsrmRoutingClient.Point(item.latitude().doubleValue(), item.longitude().doubleValue());
                double[] offAlong = offAndAlong(p, main.path());
                if (offAlong[0] <= corridorKm) near.add(new Near(item, p, offAlong[0], offAlong[1]));
            }
            var places = new ArrayList<AlongPlace>();
            for (var n : spread(near, length, MAX_ALONG)) {
                var via = routing.route(List.of(point(a), n.point(), point(b)), deadline);
                if (via.status() != OsrmRoutingClient.Status.VERIFIED || via.distanceMeters() == null) continue;
                double extra = Math.max(0, via.distanceMeters() - estimate.distanceMeters());
                places.add(new AlongPlace(n.item().id(), n.item().name(), n.item().categoryName(), round(n.alongKm()), Math.round(extra)));
            }
            // NEWFEATURES F2: places near the road whose detour could not be verified are not "no place in the catalog".
            if (places.isEmpty() && !near.isEmpty())
                return new AlongRoute(AlongStatus.UNAVAILABLE, a, b, corridorKm, List.of(), estimate.attribution());
            return new AlongRoute(AlongStatus.VERIFIED, a, b, corridorKm, List.copyOf(places), estimate.attribution());
        } catch (AiProviderCapacity.CapacityExceededException error) {
            return new AlongRoute(AlongStatus.UNAVAILABLE, a, b, corridorKm, List.of(), null);
        }
    }

    /** A catalog place within the corridor: its distance off the route and along it (km). */
    record Near(LocationService.PublicView item, OsrmRoutingClient.Point point, double offKm, double alongKm) {}

    /**
     * P7b: at most {@code max} places spread over the route: the route is cut into {@code max} equal stretches and the
     * place closest to the road is taken from each; spare slots go to the next closest places. Returned in route order.
     * Taking the first places in route order instead could list only places at the start of the trip.
     */
    static List<Near> spread(List<Near> near, double routeKm, int max) {
        var byOff = near.stream().sorted(Comparator.comparingDouble(Near::offKm).thenComparing(n -> n.item().id())).toList();
        var chosen = new LinkedHashSet<Near>();
        if (routeKm > 0) {
            var taken = new java.util.HashSet<Integer>();
            for (var n : byOff) {
                int stretch = (int) Math.min(max - 1, Math.max(0, Math.floor(n.alongKm() / routeKm * max)));
                if (taken.add(stretch)) chosen.add(n);
            }
        }
        for (var n : byOff) { if (chosen.size() >= max) break; chosen.add(n); }
        return chosen.stream().limit(max).sorted(Comparator.comparingDouble(Near::alongKm).thenComparing(n -> n.item().id())).toList();
    }

    /** Trip date, optional departure and the curated facts of the active catalog, by location id. */
    private record Trip(LocalDate date, LocalDateTime departure, Map<String, VisitMetadata> facts) {
        Moment departureMoment() { return departure == null ? null : moment(departure); }
    }

    private Plan oneWay(End a, End b, Trip trip, List<LocationService.PublicView> catalog, List<String> stopIds, AiRequestDeadline deadline) {
        LocalDate date = trip.date();
        var main = routing.routeWithPath(List.of(point(a), point(b)), deadline);
        var estimate = main.estimate();
        if (estimate.status() != OsrmRoutingClient.Status.VERIFIED)
            return new Plan("ONE_WAY", estimate.status(), a, b, date, null, null, corridorKm, List.of(), List.of(), null, null, List.of(), null,
                estimate.attribution(), unavailable(estimate.status()), trip.departureMoment(), List.of(), null, null);
        var near = new ArrayList<Candidate>();
        for (var item : catalog) {
            var p = new OsrmRoutingClient.Point(item.latitude().doubleValue(), item.longitude().doubleValue());
            double[] offAlong = offAndAlong(p, main.path());
            if (offAlong[0] <= corridorKm) near.add(candidate(item, p, offAlong[0], offAlong[1], null, date));
        }
        near.sort(Comparator.comparingDouble(Candidate::alongRouteKm).thenComparing(Candidate::locationId));
        var kept = near.size() > MAX_CANDIDATES ? near.subList(0, MAX_CANDIDATES) : near;
        var withDetour = new ArrayList<Candidate>();
        for (var c : kept) {
            var via = routing.route(List.of(point(a), new OsrmRoutingClient.Point(c.latitude(), c.longitude()), point(b)), deadline);
            withDetour.add(detour(c, via, estimate, trip));
        }
        return finish("ONE_WAY", a, b, trip, estimate, main.path(), withDetour, stopIds, deadline);
    }

    private Plan loop(End a, Trip trip, List<LocationService.PublicView> catalog, List<String> stopIds, AiRequestDeadline deadline) {
        LocalDate date = trip.date();
        var near = new ArrayList<Candidate>();
        var origin = point(a);
        for (var item : catalog) {
            var p = new OsrmRoutingClient.Point(item.latitude().doubleValue(), item.longitude().doubleValue());
            double km = haversineKm(origin, p);
            if (km <= loopRadiusKm) near.add(candidate(item, p, km, km, null, date));
        }
        near.sort(Comparator.comparingDouble(Candidate::offRouteKm).thenComparing(Candidate::locationId));
        var kept = near.size() > MAX_CANDIDATES ? near.subList(0, MAX_CANDIDATES) : near;
        var withDetour = new ArrayList<Candidate>();
        for (var c : kept) {
            var round = routing.route(List.of(origin, new OsrmRoutingClient.Point(c.latitude(), c.longitude()), origin), deadline);
            withDetour.add(detour(c, round, null, trip));
        }
        var none = new OsrmRoutingClient.Estimate(OsrmRoutingClient.Status.VERIFIED, 0.0, 0.0, "© OpenStreetMap contributors; OSRM driving estimate");
        return finish("LOOP", a, a, trip, none, List.of(origin), withDetour, stopIds, deadline);
    }

    private Plan finish(String mode, End a, End b, Trip trip, OsrmRoutingClient.Estimate main, List<OsrmRoutingClient.Point> mainPath,
                        List<Candidate> candidates, List<String> stopIds, AiRequestDeadline deadline) {
        LocalDate date = trip.date();
        Moment departure = trip.departureMoment();
        boolean loop = "LOOP".equals(mode);
        String note = loop
            ? "Nhận và trả cùng chi nhánh: các điểm gợi ý nằm trong " + format(loopRadiusKm) + " km quanh chi nhánh; quãng đường là đi và về."
            : "Các điểm gợi ý nằm trong " + format(corridorKm) + " km quanh tuyến chính, xếp theo thứ tự dọc tuyến.";
        if (stopIds.isEmpty()) {
            String url = loop ? null : mapsUrl(a, b, List.of());
            Moment end = loop || trip.departure() == null ? null : moment(after(trip.departure(), main.durationSeconds()));
            return new Plan(mode, OsrmRoutingClient.Status.VERIFIED, a, b, date, main.distanceMeters(), main.durationSeconds(), corridorKm,
                List.copyOf(candidates), List.of(), main.distanceMeters(), main.durationSeconds(), mainPath, url, main.attribution(), note,
                departure, List.of(), end, null);
        }
        var byId = new java.util.HashMap<String, Candidate>();
        candidates.forEach(c -> byId.put(c.locationId(), c));
        for (String id : stopIds)
            if (!byId.containsKey(id)) throw DomainException.bad("Điểm ghé không nằm trong danh sách gợi ý của tuyến này.");
        var ordered = candidates.stream().filter(c -> stopIds.contains(c.locationId())).toList();
        var points = new ArrayList<OsrmRoutingClient.Point>();
        points.add(point(a));
        ordered.forEach(c -> points.add(new OsrmRoutingClient.Point(c.latitude(), c.longitude())));
        points.add(point(b));
        var chosen = routing.routeWithPath(points, deadline);
        var estimate = chosen.estimate();
        var orderedIds = ordered.stream().map(Candidate::locationId).toList();
        if (estimate.status() != OsrmRoutingClient.Status.VERIFIED)
            return new Plan(mode, estimate.status(), a, b, date, main.distanceMeters(), main.durationSeconds(), corridorKm, List.copyOf(candidates),
                orderedIds, null, null, List.of(), null, estimate.attribution(), unavailable(estimate.status()), departure, List.of(), null, null);
        var timetable = timetable(trip, ordered, estimate.legs());
        return new Plan(mode, OsrmRoutingClient.Status.VERIFIED, a, b, date, main.distanceMeters(), main.durationSeconds(), corridorKm,
            List.copyOf(candidates), orderedIds, estimate.distanceMeters(), estimate.durationSeconds(), chosen.path(),
            mapsUrl(a, b, ordered), estimate.attribution(), note, departure, timetable.stops(), timetable.end(), timetable.note());
    }

    private record Timetable(List<ScheduleStop> stops, Moment end, String note) {}

    /** Driving legs from OSRM plus each stop's curated visit time; stops after one without a visit time stay unscheduled. */
    static Timetable timetable(Trip trip, List<Candidate> ordered, List<OsrmRoutingClient.Leg> legs) {
        if (trip.departure() == null) return new Timetable(List.of(), null, "Chọn giờ khởi hành để xem giờ đến dự kiến từng điểm.");
        if (legs == null || legs.size() != ordered.size() + 1)
            return new Timetable(List.of(), null, "Chưa có thời gian lái xe từng chặng nên chưa tính giờ đến từng điểm.");
        var stops = new ArrayList<ScheduleStop>();
        LocalDateTime cursor = trip.departure();
        String note = null;
        for (int i = 0; i < ordered.size(); i++) {
            Candidate c = ordered.get(i);
            if (cursor == null) { stops.add(new ScheduleStop(c.locationId(), c.name(), null, c.visitMinutes(), null)); continue; }
            LocalDateTime arrive = after(cursor, legs.get(i).durationSeconds());
            Arrival arrival = arrival(trip.facts().get(c.locationId()), arrive);
            if (c.visitMinutes() == null) {
                stops.add(new ScheduleStop(c.locationId(), c.name(), arrival, null, null));
                note = "Điểm \"" + c.name() + "\" chưa có thời lượng tham quan ước tính nên chưa tính giờ cho các mốc sau.";
                cursor = null;
                continue;
            }
            LocalDateTime leave = arrive.plusMinutes(c.visitMinutes());
            stops.add(new ScheduleStop(c.locationId(), c.name(), arrival, c.visitMinutes(), moment(leave)));
            cursor = leave;
        }
        Moment end = cursor == null ? null : moment(after(cursor, legs.get(legs.size() - 1).durationSeconds()));
        return new Timetable(List.copyOf(stops), end, note);
    }

    private static Candidate detour(Candidate c, OsrmRoutingClient.Estimate via, OsrmRoutingClient.Estimate main, Trip trip) {
        if (via.status() != OsrmRoutingClient.Status.VERIFIED)
            return new Candidate(c.locationId(), c.name(), c.categoryName(), c.latitude(), c.longitude(), c.offRouteKm(), c.alongRouteKm(),
                via.status(), null, null, c.hoursOnDate(), c.weeklyHours(), c.hoursEvidence(), c.visitMinutes(), null);
        double meters = main == null ? via.distanceMeters() : Math.max(0, via.distanceMeters() - main.distanceMeters());
        double seconds = main == null ? via.durationSeconds() : Math.max(0, via.durationSeconds() - main.durationSeconds());
        // Straight from the pickup branch: the first OSRM leg of pickup → place → return (or back).
        Arrival arrival = trip.departure() == null || via.legs() == null || via.legs().isEmpty() ? null
            : arrival(trip.facts().get(c.locationId()), after(trip.departure(), via.legs().get(0).durationSeconds()));
        return new Candidate(c.locationId(), c.name(), c.categoryName(), c.latitude(), c.longitude(), c.offRouteKm(), c.alongRouteKm(),
            OsrmRoutingClient.Status.VERIFIED, meters, seconds, c.hoursOnDate(), c.weeklyHours(), c.hoursEvidence(), c.visitMinutes(), arrival);
    }

    private static Candidate candidate(LocationService.PublicView item, OsrmRoutingClient.Point p, double off, double along,
                                       OsrmRoutingClient.Status status, LocalDate date) {
        VisitMetadata m = item.metadata();
        VisitMetadata.Hours hours = m == null ? null : m.hoursOn(date);
        return new Candidate(item.id(), item.name(), item.categoryName(), p.latitude(), p.longitude(),
            round(off), round(along), status, null, null, hours, weekly(m), m == null ? null : m.hoursEvidence(),
            m == null ? null : m.durationMinutes(), null);
    }

    /** Monday → Sunday; a day without facts is UNKNOWN. Null when the place has no curated hours at all. */
    static Map<DayOfWeek, VisitMetadata.Hours> weekly(VisitMetadata m) {
        if (m == null || m.weekly() == null) return null;
        var week = new LinkedHashMap<DayOfWeek, VisitMetadata.Hours>();
        for (DayOfWeek day : DayOfWeek.values())
            week.put(day, m.weekly().getOrDefault(day, new VisitMetadata.Hours(VisitMetadata.State.UNKNOWN, List.of())));
        return week;
    }

    static Arrival arrival(VisitMetadata m, LocalDateTime at) {
        var open = m == null ? new VisitMetadata.AvailabilityAt(VisitMetadata.Availability.UNKNOWN, null)
            : m.availabilityAt(at.toLocalDate(), at.toLocalTime());
        return new Arrival(at.toLocalDate(), at.format(HH_MM), open.availability(), open.opensAt());
    }

    /** Whole minutes, rounded up, as shown to the customer. */
    private static LocalDateTime after(LocalDateTime from, Double seconds) {
        return from.plusMinutes((long) Math.ceil((seconds == null ? 0 : seconds) / 60.0));
    }

    private static Moment moment(LocalDateTime at) { return new Moment(at.toLocalDate(), at.format(HH_MM)); }

    private static LocalTime departureTime(String raw) {
        if (raw == null || raw.isBlank()) return null;
        if (!raw.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) throw DomainException.bad("Giờ khởi hành phải có định dạng HH:mm.");
        try { return LocalTime.parse(raw); } catch (DateTimeParseException e) { throw DomainException.bad("Giờ khởi hành không hợp lệ."); }
    }

    /** Distance (km) from the point to the line and the distance along the line to the closest spot. */
    static double[] offAndAlong(OsrmRoutingClient.Point p, List<OsrmRoutingClient.Point> path) {
        if (path.size() == 1) return new double[]{haversineKm(p, path.get(0)), 0};
        double best = Double.MAX_VALUE, bestAlong = 0, walked = 0;
        for (int i = 0; i + 1 < path.size(); i++) {
            var s = path.get(i); var e = path.get(i + 1);
            double cos = Math.cos(Math.toRadians(p.latitude()));
            double sx = (s.longitude() - p.longitude()) * 111.320 * cos, sy = (s.latitude() - p.latitude()) * 110.574;
            double ex = (e.longitude() - p.longitude()) * 111.320 * cos, ey = (e.latitude() - p.latitude()) * 110.574;
            double dx = ex - sx, dy = ey - sy, len2 = dx * dx + dy * dy;
            double t = len2 == 0 ? 0 : Math.max(0, Math.min(1, -(sx * dx + sy * dy) / len2));
            double cx = sx + t * dx, cy = sy + t * dy, d = Math.sqrt(cx * cx + cy * cy);
            double segment = Math.sqrt(len2);
            if (d < best) { best = d; bestAlong = walked + t * segment; }
            walked += segment;
        }
        return new double[]{best, bestAlong};
    }

    static double haversineKm(OsrmRoutingClient.Point a, OsrmRoutingClient.Point b) {
        double dLat = Math.toRadians(b.latitude() - a.latitude()), dLon = Math.toRadians(b.longitude() - a.longitude());
        double h = Math.pow(Math.sin(dLat / 2), 2) + Math.cos(Math.toRadians(a.latitude())) * Math.cos(Math.toRadians(b.latitude())) * Math.pow(Math.sin(dLon / 2), 2);
        return 2 * 6371.0088 * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    /** Public Google Maps directions link (no API key), built only from coordinates stored by the backend. */
    static String mapsUrl(End a, End b, List<Candidate> stops) {
        var url = new StringBuilder("https://www.google.com/maps/dir/?api=1&travelmode=driving")
            .append("&origin=").append(enc(coord(a.latitude(), a.longitude())))
            .append("&destination=").append(enc(coord(b.latitude(), b.longitude())));
        if (!stops.isEmpty())
            url.append("&waypoints=").append(enc(String.join("|", stops.stream().map(c -> coord(c.latitude(), c.longitude())).toList())));
        return url.toString();
    }

    private static String coord(double lat, double lon) { return String.format(Locale.ROOT, "%.7f,%.7f", lat, lon); }
    private static String enc(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static double round(double km) { return Math.round(km * 100.0) / 100.0; }
    private static String format(double km) { return km == Math.rint(km) ? Long.toString((long) km) : Double.toString(km); }
    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static OsrmRoutingClient.Point point(End e) { return new OsrmRoutingClient.Point(e.latitude(), e.longitude()); }

    private static String unavailable(OsrmRoutingClient.Status status) {
        return status == OsrmRoutingClient.Status.NO_ROUTE
            ? "Bản đồ định tuyến không tìm được đường lái xe cho tuyến này; hệ thống không ước lượng thay."
            : "Chưa tính được tuyến lúc này (dịch vụ định tuyến không phản hồi); hệ thống không ước lượng thay.";
    }

    private static List<String> stops(List<String> raw) {
        if (raw == null) return List.of();
        if (raw.stream().anyMatch(TripRouteService::blank)) throw DomainException.bad("Mã điểm ghé không hợp lệ.");
        var unique = new LinkedHashSet<>(raw.stream().map(String::strip).toList());
        if (unique.size() != raw.size()) throw DomainException.bad("Điểm ghé bị trùng.");
        if (unique.size() > MAX_STOPS) throw DomainException.bad("Chọn tối đa " + MAX_STOPS + " điểm ghé.");
        return List.copyOf(unique);
    }

    private void requireActive(String id) {
        var c = branches.coordinates(id);
        if (!"ACTIVE".equals(c.status())) throw DomainException.conflict("Chi nhánh " + c.name() + " đang tạm ngưng.");
    }

    private End end(String id) {
        var c = branches.coordinates(id);
        if (!c.located())
            throw DomainException.conflict("Chi nhánh " + c.name() + " chưa có tọa độ; quản trị viên cần cập nhật trước khi xem tuyến.");
        return new End(c.branchId(), c.name(), c.latitude().doubleValue(), c.longitude().doubleValue());
    }
}
