package com.carrental.modules.operation.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.vehicle.service.MaintenanceGuard;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NV5 (user decision 21/12/2026). Planned maintenance (Admin edit, Staff status) is refused unless the caller confirmed
 * the current list of affected bookings by its revision; an incident or a return that flags maintenance locks the car
 * at once and the list is read afterwards. Bookings are never cancelled automatically: Staff of the pickup branch
 * contacts the customer and cancels as BUSINESS, latest trip first so the route chain stays valid.
 */
@Service
public class VehicleMaintenanceService implements MaintenanceGuard {
    public record Impact(String vehicleId, String vehicleStatus, String revision, List<BookingService.MaintenanceImpact> bookings) {}
    static final String CHANGED = "Danh sách đơn bị ảnh hưởng đã thay đổi. Vui lòng xem lại danh sách trước khi chuyển xe sang bảo trì.";
    private final VehicleService vehicles;
    private final BookingService bookings;
    private final BranchService branches;
    public VehicleMaintenanceService(@Lazy VehicleService vehicles, @Lazy BookingService bookings, BranchService branches) {
        this.vehicles = vehicles; this.bookings = bookings; this.branches = branches;
    }

    /** Admin, or Staff of the branch where the car stands; booking ids, times and branches only (no customer data). */
    @Transactional
    public Impact impact(Actor actor, String vehicleId) {
        var vehicle = vehicles.lock(vehicleId);
        if (!actor.is("ADMIN")) branches.requireStaff(actor, vehicle.currentBranchId);
        var list = bookings.maintenanceImpact(vehicleId);
        return new Impact(vehicleId, vehicle.status, revision(list), list);
    }

    @Override
    public void beforePlannedMaintenance(String vehicleId, String impactRevision) {
        var list = bookings.maintenanceImpact(vehicleId);
        if (!list.isEmpty() && !revision(list).equals(impactRevision)) throw DomainException.conflict(CHANGED);
    }

    static String revision(List<BookingService.MaintenanceImpact> list) {
        var text = new StringBuilder();
        for (var b : list) text.append(b.bookingId()).append(':').append(b.status()).append(';');
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
