package com.carrental.modules.operation.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.entity.Booking;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

/**
 * NV3: condition photos of a car. Six required angles; the server time of receipt is the "taken at" time.
 * 3A: Staff of the car's current branch photographs an idle car. 3B: Staff of the pickup branch photographs it for a
 * confirmed booking, the customer answers that exact set, and handover needs the answer. 3C: Staff of the return
 * branch photographs it before receiving it back. A set becomes the car's current condition only when the handover
 * or the return succeeds; the record keeps its own copy.
 */
@Service
public class ConditionPhotoService {
    public static final List<String> SLOTS = List.of("FRONT", "BACK", "LEFT", "RIGHT", "INTERIOR", "DASHBOARD");
    static final Map<String, String> LABELS = Map.of("FRONT", "phía trước", "BACK", "phía sau", "LEFT", "bên trái",
        "RIGHT", "bên phải", "INTERIOR", "nội thất", "DASHBOARD", "đồng hồ km/xăng");

    public record Response(int revision, boolean agreed, String note, Instant at) {}
    public record PhotoSet(String kind, int revision, Instant takenAt, String actorId, String actorName, String branchId,
                           String note, Map<String, String> photos, Response response, List<Response> previous) {}
    /** What a signed-in user sees for a car: no staff identity. */
    public record VehicleSetView(String kind, Instant takenAt, String branchId, String note, List<String> slots) {}
    public record VehicleCondition(VehicleSetView current) {}
    public record BookingSetView(String kind, int revision, Instant takenAt, String branchId, String takenBy, String note,
                                 List<String> slots, Response response, List<Response> previous) {}
    public record BookingCondition(boolean required, boolean awaitingResponse, BookingSetView pending,
                                   BookingSetView handover, BookingSetView returned, VehicleSetView vehicle) {}
    public record Answer(Integer revision, Boolean agreed, String note) {}

    private final BookingService bookings; private final VehicleService vehicles; private final BranchService branches;
    private final ConditionPhotoStore store; private final ObjectMapper json; private final JdbcTemplate jdbc;
    private final Clock clock; private final TransactionTemplate transaction;
    @Value("${app.condition-photos-required:true}") boolean required = true;

    public ConditionPhotoService(BookingService bookings, VehicleService vehicles, BranchService branches, ConditionPhotoStore store,
                                 ObjectMapper json, JdbcTemplate jdbc, Clock clock, PlatformTransactionManager transactions) {
        this.bookings = bookings; this.vehicles = vehicles; this.branches = branches; this.store = store;
        this.json = json; this.jdbc = jdbc; this.clock = clock; this.transaction = new TransactionTemplate(transactions);
    }

    // ---- uploads -------------------------------------------------------------------------------------------------

    /** 3A: an idle car at the Staff member's branch. */
    public VehicleCondition photographVehicle(Actor actor, String vehicleId, Function<String, MultipartFile> files, String note) {
        actor.require("STAFF");
        return withPhotos(files, note, (photos, cleanNote) -> {
            var vehicle = vehicles.lock(vehicleId);
            branches.requireStaff(actor, vehicle.currentBranchId);
            if (bookings.vehicleOnTrip(vehicleId))
                throw DomainException.conflict("Xe đang trong chuyến thuê; chụp ảnh khi nhận trả xe.");
            var set = new PhotoSet("VEHICLE", 1, clock.instant(), actor.id(), actor.fullName(), vehicle.currentBranchId, cleanNote, photos, null, List.of());
            vehicles.publishConditionPhotos(vehicleId, write(set));
            return new VehicleCondition(vehicleView(set));
        });
    }

    /** 3B for a confirmed booking (pickup branch), 3C for a booking on the road (return branch). */
    public BookingCondition photographBooking(Actor actor, String bookingId, Function<String, MultipartFile> files, String note) {
        actor.require("STAFF");
        return withPhotos(files, note, (photos, cleanNote) -> {
            Booking b = bookings.lockDepositBooking(bookingId);
            String kind, branch;
            if ("CONFIRMED".equals(b.status)) {
                kind = "HANDOVER"; branch = b.pickupBranchId;
                branches.requireStaff(actor, branch);
                var vehicle = vehicles.lock(b.vehicleId);
                if (!"ACTIVE".equals(vehicle.status) || !branch.equals(vehicle.currentBranchId) || bookings.vehicleOnTrip(b.vehicleId))
                    throw DomainException.conflict("Xe chưa có mặt tại chi nhánh nhận; chụp ảnh khi xe sẵn sàng giao.");
            } else if ("IN_PROGRESS".equals(b.status)) {
                kind = "RETURN"; branch = b.returnBranchId;
                branches.requireStaff(actor, branch);
            } else throw DomainException.conflict("Chỉ chụp ảnh hiện trạng khi đơn đã xác nhận (giao xe) hoặc đang thuê (nhận trả).");
            PhotoSet old = read(b.conditionSet);
            var previous = new ArrayList<Response>();
            if (old != null && kind.equals(old.kind())) {
                if (old.previous() != null) previous.addAll(old.previous());
                if (old.response() != null) previous.add(old.response());
            }
            var set = new PhotoSet(kind, old == null ? 1 : old.revision() + 1, clock.instant(), actor.id(), actor.fullName(), branch,
                cleanNote, photos, null, List.copyOf(previous));
            bookings.storeConditionSet(b, write(set));
            return condition(actor, b);
        });
    }

    /** Q4 (user, 21/12/2026): the booking's customer answers the exact set; a difference needs a note and still allows handover. */
    @Transactional
    public BookingCondition answer(Actor actor, String bookingId, Answer input) {
        actor.require("USER");
        Booking b = bookings.lockDepositBooking(bookingId);
        if (!actor.id().equals(b.userId)) throw DomainException.missing();
        if (!"CONFIRMED".equals(b.status)) throw DomainException.conflict("Chỉ phản hồi ảnh hiện trạng trước khi nhận xe.");
        if (input == null || input.revision() == null || input.agreed() == null) throw DomainException.bad("Thiếu lần chụp hoặc lựa chọn phản hồi.");
        PhotoSet set = read(b.conditionSet);
        if (set == null || !"HANDOVER".equals(set.kind())) throw DomainException.conflict("Chi nhánh chưa chụp ảnh hiện trạng cho đơn này.");
        if (set.revision() != input.revision()) throw DomainException.conflict("Ảnh hiện trạng vừa được chụp lại. Vui lòng xem ảnh mới rồi phản hồi.");
        if (set.response() != null) throw DomainException.conflict("Bạn đã phản hồi lần chụp này.");
        String note = clean(input.note());
        if (!input.agreed() && note == null) throw DomainException.bad("Ghi rõ điểm khác biệt so với xe thực tế.");
        var answered = new PhotoSet(set.kind(), set.revision(), set.takenAt(), set.actorId(), set.actorName(), set.branchId(), set.note(),
            set.photos(), new Response(set.revision(), input.agreed(), input.agreed() ? null : note, clock.instant()), set.previous());
        bookings.storeConditionSet(b, write(answered));
        return condition(actor, b);
    }

    // ---- handover / return gate ------------------------------------------------------------------------------------

    /**
     * Called by RentalWorkflow in the transition's transaction, after the booking changed. Returns the set to copy into
     * the record (or null) and publishes it as the car's current condition. Refusing rolls the transition back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String forTransition(Booking b) {
        boolean handover = "IN_PROGRESS".equals(b.status);
        String kind = handover ? "HANDOVER" : "RETURN";
        PhotoSet set = read(b.conditionSet);
        boolean present = set != null && kind.equals(set.kind());
        if (required) {
            if (!present) throw DomainException.bad(handover ? "Cần chụp đủ 6 ảnh hiện trạng trước khi giao xe." : "Cần chụp đủ 6 ảnh hiện trạng trước khi nhận trả xe.");
            if (handover && (set.response() == null || set.response().revision() != set.revision()))
                throw DomainException.conflict("Khách chưa xác nhận ảnh hiện trạng lần chụp mới nhất.");
        }
        if (!present) return null;
        String copy = write(set);
        vehicles.publishConditionPhotos(b.vehicleId, write(new PhotoSet(kind, set.revision(), set.takenAt(), set.actorId(), set.actorName(),
            set.branchId(), set.note(), set.photos(), null, List.of())));
        return copy;
    }

    // ---- reads -----------------------------------------------------------------------------------------------------

    public VehicleCondition vehicle(String vehicleId) {
        PhotoSet set = read(vehicles.conditionPhotos(vehicleId));
        return new VehicleCondition(set == null ? null : vehicleView(set));
    }
    public byte[] vehiclePhoto(String vehicleId, String slot) {
        return photo(read(vehicles.conditionPhotos(vehicleId)), slot);
    }
    @Transactional(readOnly = true)
    public BookingCondition booking(Actor actor, String bookingId) { return condition(actor, bookings.require(actor, bookingId)); }
    @Transactional(readOnly = true)
    public byte[] bookingPhoto(Actor actor, String bookingId, String source, String slot) {
        Booking b = bookings.require(actor, bookingId);
        return photo(switch (source) {
            case "pending" -> read(b.conditionSet);
            case "handover" -> record(b.id, "HANDOVER");
            case "return" -> record(b.id, "RETURN");
            default -> throw DomainException.missing();
        }, slot);
    }

    private BookingCondition condition(Actor actor, Booking b) {
        PhotoSet pending = read(b.conditionSet), handover = record(b.id, "HANDOVER"), returned = record(b.id, "RETURN");
        boolean staffView = !actor.is("USER");
        boolean awaiting = "CONFIRMED".equals(b.status) && pending != null && "HANDOVER".equals(pending.kind()) && pending.response() == null;
        PhotoSet current = read(vehicles.conditionPhotos(b.vehicleId));
        return new BookingCondition(required, awaiting, bookingView(pending, staffView), bookingView(handover, staffView),
            bookingView(returned, staffView), current == null ? null : vehicleView(current));
    }
    private PhotoSet record(String bookingId, String kind) {
        var rows = jdbc.queryForList("select condition_photos from vehicle_handover_records where booking_id=? and kind=?", String.class, bookingId, kind);
        return rows.isEmpty() ? null : read(rows.getFirst());
    }
    private byte[] photo(PhotoSet set, String slot) {
        if (set == null || set.photos() == null || !SLOTS.contains(slot)) throw DomainException.missing();
        return store.read(set.photos().get(slot));
    }
    private VehicleSetView vehicleView(PhotoSet s) { return new VehicleSetView(s.kind(), s.takenAt(), s.branchId(), s.note(), slots(s)); }
    private BookingSetView bookingView(PhotoSet s, boolean staffView) {
        return s == null ? null : new BookingSetView(s.kind(), s.revision(), s.takenAt(), s.branchId(), staffView ? s.actorName() : null,
            s.note(), slots(s), s.response(), s.previous() == null ? List.of() : s.previous());
    }
    private static List<String> slots(PhotoSet s) { return SLOTS.stream().filter(s.photos()::containsKey).toList(); }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    private interface Body<T> { T apply(Map<String, String> photos, String note); }
    /** Validates and stores the six files before the transaction; files of a failed request are discarded. */
    private <T> T withPhotos(Function<String, MultipartFile> files, String note, Body<T> body) {
        String cleanNote = clean(note);
        var normalized = new LinkedHashMap<String, byte[]>();
        for (String slot : SLOTS) normalized.put(slot, store.normalize(files.apply(slot.toLowerCase(Locale.ROOT)), LABELS.get(slot)));
        var digests = new HashSet<String>();
        for (var entry : normalized.entrySet())
            if (!digests.add(Base64.getEncoder().encodeToString(sha256(entry.getValue()))))
                throw DomainException.bad("Ảnh " + LABELS.get(entry.getKey()) + " trùng với một ảnh khác. Cần 6 ảnh của 6 góc.");
        var keys = new LinkedHashMap<String, String>();
        try {
            normalized.forEach((slot, bytes) -> keys.put(slot, store.write(bytes)));
            return transaction.execute(status -> body.apply(Map.copyOf(keys), cleanNote));
        } catch (RuntimeException e) {
            keys.values().forEach(store::discard);
            throw e;
        }
    }
    private static byte[] sha256(byte[] bytes) {
        try { return java.security.MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static String clean(String note) {
        if (note == null || note.isBlank()) return null;
        String value = note.strip();
        if (value.length() > 1000) throw DomainException.bad("Ghi chú tối đa 1000 ký tự.");
        return value;
    }
    private PhotoSet read(String value) {
        if (value == null || value.isBlank()) return null;
        try { return json.readValue(value, PhotoSet.class); } catch (JsonProcessingException e) { throw new IllegalStateException("Dữ liệu ảnh hiện trạng hỏng.", e); }
    }
    private String write(PhotoSet set) {
        try { return json.writeValueAsString(set); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
}
