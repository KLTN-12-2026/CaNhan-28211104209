package com.carrental.modules.operation.service;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VehicleSpecCorrectionService {
    private final VehicleService vehicles;
    private final BookingService bookings;
    public VehicleSpecCorrectionService(VehicleService vehicles, BookingService bookings) {
        this.vehicles = vehicles; this.bookings = bookings;
    }
    @Transactional
    public VehicleService.View correct(Actor actor, String id, VehicleService.CorrectionInput input) {
        actor.require("ADMIN");
        // Same lock order as booking creation: vehicle, then its bookings. No entity crosses this coordination API.
        vehicles.lock(id);
        if (bookings.blocksVehicleSpecCorrection(id)) throw DomainException.conflict("Xe còn đơn chưa kết thúc nên chưa thể đính chính thông số.");
        return vehicles.applyCorrection(actor, id, input);
    }
}
