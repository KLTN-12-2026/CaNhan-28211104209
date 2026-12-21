package com.carrental.modules.operation.service;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.booking.service.VehicleSwapService;
import com.carrental.modules.contract.service.ContractService;
import com.carrental.security.Actor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** NV5c: moving a confirmed booking to another car and reissuing its contract happen in one transaction, or not at all. */
@Service
public class VehicleSwapWorkflow {
    private final VehicleSwapService swaps;
    private final BookingService bookings;
    private final ContractService contracts;

    public VehicleSwapWorkflow(VehicleSwapService swaps, BookingService bookings, ContractService contracts) {
        this.swaps = swaps; this.bookings = bookings; this.contracts = contracts;
    }

    @Transactional
    public VehicleSwapService.Candidates candidates(Actor staff, String id) { return swaps.candidates(staff, id); }

    // Locks are taken before the booking is read; read committed so the reads after each wait see the other transaction's commit.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingService.View propose(Actor staff, String id, long version, String replacementVehicleId, String reason) {
        return swaps.propose(staff, id, version, replacementVehicleId, reason);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingService.View accept(Actor customer, String id, String proposalId, long version) {
        var booking = swaps.accept(customer, id, proposalId, version);
        var view = bookings.view(booking);
        contracts.reissue(view, "Đổi sang xe " + view.vehicleName() + " theo đồng ý của khách khi xe đã đặt đang bảo trì.");
        return view;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public BookingService.View decline(Actor customer, String id, String proposalId, long version) {
        return swaps.decline(customer, id, proposalId, version);
    }
}
