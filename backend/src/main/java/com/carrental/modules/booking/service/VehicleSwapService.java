package com.carrental.modules.booking.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.entity.Booking;
import com.carrental.modules.booking.repository.BookingRepository;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.user.service.AccountService;
import com.carrental.modules.user.service.LicensePolicy;
import com.carrental.modules.user.service.LicenseService;
import com.carrental.modules.vehicle.entity.Vehicle;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * NV5c: while a booking's car is in maintenance, Staff of the pickup branch may propose another car; the booking moves
 * only when its customer accepts. Dates, branches, price, deposit and recorded money stay exactly as confirmed.
 * Locks: customer account -> both cars by id -> booking -> schedules of the cars (same order as every booking change).
 */
@Service
public class VehicleSwapService {
    public record Candidate(String vehicleId, String name, String plate, int seats, String transmission, long listDailyPrice, String currentBranchId) {}
    public record Candidates(String bookingId, long version, String vehicleId, String vehicleName, int seats, String transmission,
                             long dailyPrice, long total, Instant cutoff, List<Candidate> vehicles) {}

    private final BookingService bookings;
    private final BookingRepository repo;
    private final VehicleService vehicles;
    private final LicenseService licenses;
    private final AccountService accounts;
    private final BranchService branches;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    @PersistenceContext private EntityManager entityManager;

    public VehicleSwapService(BookingService bookings, BookingRepository repo, VehicleService vehicles, LicenseService licenses,
                              AccountService accounts, BranchService branches, JdbcTemplate jdbc, Clock clock) {
        this.bookings = bookings; this.repo = repo; this.vehicles = vehicles; this.licenses = licenses;
        this.accounts = accounts; this.branches = branches; this.jdbc = jdbc; this.clock = clock;
    }

    /** Cars that could take this booking now (read only; the proposal and the acceptance check again under locks). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Candidates candidates(Actor staff, String id) {
        staff.require("STAFF");
        Booking b = bookings.require(staff, id);
        branches.requireStaff(staff, b.pickupBranchId);
        Vehicle original = vehicles.get(b.vehicleId);
        Instant now = clock.instant();
        swappable(b, original, now);
        String chain = chainProblem(original, null, b.id, now, false);
        if (chain != null) throw DomainException.conflict(chain);
        var license = licenses.forBooking(b.userId);
        var list = new ArrayList<Candidate>();
        for (Vehicle v : vehicles.all()) {
            if (problem(b, original, v, now, false) != null) continue;
            if (license == null || "REJECTED".equals(license.status()) || !LicensePolicy.compatible(license.scheme(), license.licenseClass(),
                license.automaticOnly(), v.transmission, v.seats, license.expiresOn(), b.endAt)) continue;
            list.add(new Candidate(v.id, v.name, v.plate, v.seats, v.transmission, v.dailyPrice, v.currentBranchId));
        }
        return new Candidates(b.id, b.version, original.id, b.vehicleName, original.seats, original.transmission, b.dailyPrice, b.total, VehicleSwapPolicy.cutoff(b), list);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public BookingService.View propose(Actor staff, String id, long version, String replacementId, String reason) {
        staff.require("STAFF");
        if (replacementId == null || replacementId.isBlank()) throw DomainException.bad("Cần chọn xe thay thế.");
        if (reason == null || reason.isBlank() || reason.strip().length() > 500) throw DomainException.bad("Cần lý do đổi xe, tối đa 500 ký tự.");
        String vehicleId = repo.findVehicleIdById(id).orElseThrow(DomainException::missing);
        if (vehicleId.equals(replacementId)) throw DomainException.bad("Chọn một xe khác xe hiện tại của đơn.");
        accounts.lock(repo.findUserIdById(id).orElseThrow(DomainException::missing));
        var cars = lockCars(vehicleId, replacementId);
        Booking b = lockBooking(id);
        bookings.require(staff, id);
        branches.requireStaff(staff, b.pickupBranchId);
        if (!vehicleId.equals(b.vehicleId) || b.version != version) throw DomainException.conflict("Đơn đã thay đổi. Vui lòng tải lại trước khi đề xuất đổi xe.");
        Vehicle original = cars.get(vehicleId), replacement = cars.get(replacementId);
        Instant now = clock.instant();
        swappable(b, original, now);
        requireFits(b, original, replacement, now);
        var current = VehicleSwapPolicy.read(b.vehicleSwapProposal);
        if (current != null && VehicleSwapPolicy.PROPOSED.equals(current.get("status"))) {
            current.put("status", VehicleSwapPolicy.expired(current, now) ? VehicleSwapPolicy.EXPIRED : VehicleSwapPolicy.SUPERSEDED);
            current.put("closedAt", now.toString());
            b.vehicleSwapHistory = VehicleSwapPolicy.append(b.vehicleSwapHistory, current);
        }
        Instant cutoff = VehicleSwapPolicy.cutoff(b), answerBy = now.plus(VehicleSwapPolicy.ANSWER_WINDOW);
        var p = new LinkedHashMap<String, Object>();
        p.put("schema", 1);
        p.put("id", UUID.randomUUID().toString());
        p.put("status", VehicleSwapPolicy.PROPOSED);
        p.put("originalVehicleId", original.id);
        p.put("originalVehicleName", b.vehicleName);
        p.put("originalPlate", original.plate);
        p.put("originalListDailyPrice", original.dailyPrice);
        p.put("replacementVehicleId", replacement.id);
        p.put("replacementVehicleName", replacement.name);
        p.put("replacementPlate", replacement.plate);
        p.put("replacementSeats", replacement.seats);
        p.put("replacementTransmission", replacement.transmission);
        p.put("replacementListDailyPrice", replacement.dailyPrice);
        p.put("dailyPrice", b.dailyPrice);
        p.put("total", b.total);
        p.put("priceNote", VehicleSwapPolicy.PRICE_NOTE);
        p.put("reason", reason.strip());
        p.put("proposedBy", staff.id());
        p.put("proposedAt", now.toString());
        p.put("expiresAt", (answerBy.isBefore(cutoff) ? answerBy : cutoff).toString());
        b.vehicleSwapProposal = VehicleSwapPolicy.write(p);
        repo.flush();
        bookings.history(b, "CONFIRMED", staff, "Đề xuất đổi sang xe " + replacement.name + " (" + replacement.plate + ") vì xe của đơn đang bảo trì; chờ khách đồng ý. Lý do: " + reason.strip());
        return bookings.view(b);
    }

    /** The customer accepts: the booking moves to the proposed car; the caller reissues the contract in the same transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Booking accept(Actor customer, String id, String proposalId, long version) {
        customer.require("USER");
        String vehicleId = repo.findVehicleIdById(id).orElseThrow(DomainException::missing);
        var stored = VehicleSwapPolicy.read(jdbc.queryForObject("select vehicle_swap_proposal from bookings where id=?", String.class, id));
        if (stored == null) throw DomainException.conflict("Đơn không có đề xuất đổi xe.");
        String replacementId = (String) stored.get("replacementVehicleId");
        accounts.lock(repo.findUserIdById(id).orElseThrow(DomainException::missing));
        var cars = lockCars(vehicleId, replacementId);
        Booking b = lockBooking(id);
        var p = answerable(customer, b, id, proposalId, version);
        if (!vehicleId.equals(b.vehicleId) || !replacementId.equals(p.get("replacementVehicleId")))
            throw DomainException.conflict("Đề xuất đổi xe đã thay đổi. Vui lòng tải lại đơn.");
        Vehicle original = cars.get(vehicleId), replacement = cars.get(replacementId);
        Instant now = clock.instant();
        swappable(b, original, now);
        requireFits(b, original, replacement, now);
        p.put("status", VehicleSwapPolicy.ACCEPTED);
        p.put("respondedAt", now.toString());
        var entry = new LinkedHashMap<>(p);
        entry.put("conditionSetBefore", b.conditionSet);
        b.vehicleSwapHistory = VehicleSwapPolicy.append(b.vehicleSwapHistory, entry);
        b.vehicleSwapProposal = VehicleSwapPolicy.write(p);
        b.vehicleId = replacement.id;
        b.vehicleName = replacement.name;
        b.conditionSet = null; // photos of the first car do not describe the replacement; Staff takes them again before handover
        repo.flush();
        bookings.history(b, "CONFIRMED", customer, "Khách đồng ý đổi từ xe " + p.get("originalVehicleName") + " (" + p.get("originalPlate") + ") sang xe "
            + replacement.name + " (" + replacement.plate + "); giá thuê và tiền cọc giữ nguyên, hợp đồng được phát hành lại.");
        return b;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public BookingService.View decline(Actor customer, String id, String proposalId, long version) {
        customer.require("USER");
        Booking b = bookings.lockDepositBooking(id);
        var p = answerable(customer, b, id, proposalId, version);
        Instant now = clock.instant();
        p.put("status", VehicleSwapPolicy.DECLINED);
        p.put("respondedAt", now.toString());
        b.vehicleSwapHistory = VehicleSwapPolicy.append(b.vehicleSwapHistory, p);
        b.vehicleSwapProposal = VehicleSwapPolicy.write(p);
        repo.flush();
        bookings.history(b, "CONFIRMED", customer, "Khách không đồng ý đổi sang xe " + p.get("replacementVehicleName") + "; chi nhánh liên hệ khách và hủy đơn do nguyên nhân kinh doanh nếu không có phương án khác.");
        return bookings.view(b);
    }

    private Map<String, Object> answerable(Actor customer, Booking b, String id, String proposalId, long version) {
        bookings.require(customer, id);
        if (!customer.id().equals(b.userId)) throw DomainException.forbidden();
        var p = VehicleSwapPolicy.read(b.vehicleSwapProposal);
        if (p == null || !Objects.equals(proposalId, p.get("id")) || b.version != version)
            throw DomainException.conflict("Đề xuất đổi xe đã thay đổi. Vui lòng tải lại đơn.");
        if (!VehicleSwapPolicy.PROPOSED.equals(p.get("status"))) throw DomainException.conflict("Đề xuất đổi xe này đã được trả lời.");
        if (VehicleSwapPolicy.expired(p, clock.instant())) throw DomainException.conflict("Đề xuất đổi xe đã hết hạn. Vui lòng liên hệ chi nhánh nhận xe.");
        if (!"CONFIRMED".equals(b.status)) throw DomainException.conflict("Chỉ trả lời đề xuất đổi xe khi đơn đã xác nhận và chưa giao xe.");
        return p;
    }

    private void swappable(Booking b, Vehicle original, Instant now) {
        if (!"CONFIRMED".equals(b.status) || jdbc.queryForObject("select count(*) from vehicle_handover_records where booking_id=? and kind='HANDOVER'", Long.class, b.id) > 0)
            throw DomainException.conflict("Chỉ đổi xe cho đơn đã xác nhận và chưa giao xe.");
        if (!"MAINTENANCE".equals(original.status)) throw DomainException.conflict("Chỉ đổi xe khi xe của đơn đang bảo trì.");
        if (!now.isBefore(VehicleSwapPolicy.cutoff(b))) throw DomainException.conflict("Đã hết thời hạn nhận xe của đơn; không đổi xe.");
    }

    /** Under locks: the replacement suits the trip and the customer, and both cars' schedules stay valid. */
    private void requireFits(Booking b, Vehicle original, Vehicle replacement, Instant now) {
        String problem = problem(b, original, replacement, now, true);
        if (problem != null) throw DomainException.conflict(problem);
        licenses.eligible(b.userId, replacement.transmission, replacement.seats, b.endAt);
        String chain = chainProblem(original, null, b.id, now, true);
        if (chain != null) throw DomainException.conflict(chain);
    }

    private String problem(Booking b, Vehicle original, Vehicle v, Instant now, boolean locked) {
        if (v.id.equals(original.id)) return "Chọn một xe khác xe hiện tại của đơn.";
        if (!"ACTIVE".equals(v.status)) return "Xe thay thế không ở trạng thái hoạt động.";
        if (!Objects.equals(v.transmission, original.transmission)) return "Xe thay thế phải cùng loại hộp số với xe đã đặt.";
        if (v.seats < original.seats) return "Xe thay thế phải có số chỗ không ít hơn xe đã đặt.";
        String papers = vehicles.documentIssue(v.inspectionExpiresOn, v.insuranceExpiresOn, b.endAt);
        if (papers != null) return papers;
        String chain = chainProblem(v, b, b.id, now, locked);
        return chain == null ? null : "Lịch của xe thay thế không phù hợp: " + chain;
    }

    /** Schedule check of a car with {@code added} placed on it and {@code excluded} removed; locked reads take the schedule rows. */
    private String chainProblem(Vehicle v, Booking added, String excluded, Instant now, boolean locked) {
        var source = locked ? repo.lockScheduleByVehicleId(v.id) : repo.findByVehicleIdOrderByStartAtAsc(v.id);
        var rows = new ArrayList<SchedulePolicy.Slot>();
        for (Booking other : source) if (!other.id.equals(excluded)) rows.add(bookings.slot(other));
        if (added != null) rows.add(bookings.slot(added));
        try {
            SchedulePolicy.validate(v.currentBranchId, rows, now);
            return null;
        } catch (DomainException e) {
            return added == null ? "Cần xử lý trước các đơn sau của xe này (đơn muộn nhất trước): " + e.getMessage() : e.getMessage();
        }
    }

    private Map<String, Vehicle> lockCars(String first, String second) {
        var cars = new LinkedHashMap<String, Vehicle>();
        for (String id : new TreeSet<>(List.of(first, second))) cars.put(id, vehicles.lock(id));
        return cars;
    }

    private Booking lockBooking(String id) {
        Booking b = repo.lock(id).orElseThrow(DomainException::missing);
        entityManager.refresh(b, LockModeType.PESSIMISTIC_WRITE);
        return b;
    }
}
