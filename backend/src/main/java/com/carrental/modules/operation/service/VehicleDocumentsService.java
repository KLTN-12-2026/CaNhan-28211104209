package com.carrental.modules.operation.service;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NV7 (user decision 21/12/2026): Admin records the car's inspection and insurance expiry. Dates are saved as entered;
 * bookings whose return day they no longer cover are listed for Staff (confirmation and handover will refuse them).
 */
@Service
public class VehicleDocumentsService {
    public record Result(VehicleService.View vehicle, List<BookingService.DocumentsGap> affected) {}
    private final VehicleService vehicles;
    private final BookingService bookings;
    public VehicleDocumentsService(VehicleService vehicles, BookingService bookings) {
        this.vehicles = vehicles; this.bookings = bookings;
    }
    @Transactional
    public Result update(Actor actor, String id, VehicleService.DocumentsInput input) {
        actor.require("ADMIN");
        if (input == null) throw com.carrental.exception.DomainException.bad("Thiếu hạn giấy tờ xe.");
        vehicles.lock(id);
        var view = vehicles.applyDocuments(actor, id, input);
        return new Result(view, bookings.bookingsBeyondDocuments(id, input.inspectionExpiresOn(), input.insuranceExpiresOn()));
    }
}
