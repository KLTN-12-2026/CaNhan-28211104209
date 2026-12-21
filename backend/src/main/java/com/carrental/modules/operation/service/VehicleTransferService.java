package com.carrental.modules.operation.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** NV6 (user decision 21/12/2026): only Admin records that a car now stands at another branch, with a reason. */
@Service
public class VehicleTransferService {
    private final VehicleService vehicles;
    private final BranchService branches;
    private final BookingService bookings;
    public VehicleTransferService(VehicleService vehicles, BranchService branches, BookingService bookings) {
        this.vehicles = vehicles; this.branches = branches; this.bookings = bookings;
    }
    @Transactional
    public VehicleService.View transfer(Actor actor, String id, VehicleService.TransferInput input) {
        actor.require("ADMIN");
        if (input == null) throw DomainException.bad("Thiếu thông tin điều chuyển.");
        // Same lock order as booking creation: vehicle, branch, then the car's bookings.
        vehicles.lock(id);
        branches.lockActive(input.toBranchId());
        if (bookings.blocksVehicleTransfer(id))
            throw DomainException.conflict("Xe còn đơn đang giữ lịch (đang thuê, đã xác nhận, đang giữ chỗ hoặc còn ngày giữ sau trả sớm) nên chưa thể điều chuyển.");
        return vehicles.applyTransfer(actor, id, input);
    }
}
