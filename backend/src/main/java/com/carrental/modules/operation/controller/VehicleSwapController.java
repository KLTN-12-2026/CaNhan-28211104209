package com.carrental.modules.operation.controller;

import com.carrental.modules.booking.service.BookingService;
import com.carrental.modules.booking.service.VehicleSwapService;
import com.carrental.modules.operation.service.VehicleSwapWorkflow;
import com.carrental.security.Actor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** NV5c: Staff of the pickup branch proposes another car for a booking whose car is in maintenance; the customer answers. */
@RestController
@RequestMapping("/api/v1/bookings/{id}/vehicle-swap")
public class VehicleSwapController {
    private final VehicleSwapWorkflow workflow;

    public VehicleSwapController(VehicleSwapWorkflow workflow) { this.workflow = workflow; }

    public record Proposal(long version, String replacementVehicleId, String reason) {}
    public record Answer(long version) {}

    @GetMapping("/candidates")
    public VehicleSwapService.Candidates candidates(@AuthenticationPrincipal Actor a, @PathVariable String id) {
        return workflow.candidates(a, id);
    }

    @PostMapping
    public BookingService.View propose(@AuthenticationPrincipal Actor a, @PathVariable String id, @RequestBody Proposal body) {
        return workflow.propose(a, id, body.version(), body.replacementVehicleId(), body.reason());
    }

    @PostMapping("/{proposalId}/accept")
    public BookingService.View accept(@AuthenticationPrincipal Actor a, @PathVariable String id, @PathVariable String proposalId, @RequestBody Answer body) {
        return workflow.accept(a, id, proposalId, body.version());
    }

    @PostMapping("/{proposalId}/decline")
    public BookingService.View decline(@AuthenticationPrincipal Actor a, @PathVariable String id, @PathVariable String proposalId, @RequestBody Answer body) {
        return workflow.decline(a, id, proposalId, body.version());
    }
}
