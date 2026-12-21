package com.carrental.modules.operation.controller;

import com.carrental.modules.operation.service.VehicleMaintenanceService;
import com.carrental.security.Actor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** NV5: the bookings a car in (or going into) maintenance cannot serve, with the revision planned maintenance confirms. */
@RestController
@RequestMapping("/api/v1/vehicles")
public class VehicleMaintenanceController {
    private final VehicleMaintenanceService service;
    public VehicleMaintenanceController(VehicleMaintenanceService service) { this.service = service; }

    @GetMapping("/{id}/maintenance-impact")
    public VehicleMaintenanceService.Impact impact(@AuthenticationPrincipal Actor actor, @PathVariable String id) {
        return service.impact(actor, id);
    }
}
