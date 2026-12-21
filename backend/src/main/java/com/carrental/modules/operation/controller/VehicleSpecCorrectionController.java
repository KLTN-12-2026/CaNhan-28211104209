package com.carrental.modules.operation.controller;

import com.carrental.modules.operation.service.VehicleSpecCorrectionService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/vehicles")
public class VehicleSpecCorrectionController {
    private final VehicleSpecCorrectionService corrections;
    private final VehicleService vehicles;
    private final com.carrental.modules.operation.service.VehicleTransferService transfers;
    private final com.carrental.modules.operation.service.VehicleDocumentsService documents;
    public VehicleSpecCorrectionController(VehicleSpecCorrectionService corrections, VehicleService vehicles,
                                           com.carrental.modules.operation.service.VehicleTransferService transfers,
                                           com.carrental.modules.operation.service.VehicleDocumentsService documents) {
        this.corrections = corrections; this.vehicles = vehicles; this.transfers = transfers; this.documents = documents;
    }
    /** NV6: Admin records a move of the car to another branch. */
    @PostMapping("/{id}/transfer")
    public VehicleService.View transfer(@AuthenticationPrincipal Actor actor, @PathVariable String id,
                                        @RequestBody VehicleService.TransferInput input) {
        return transfers.transfer(actor, id, input);
    }
    /** NV7: Admin enters both expiry dates; the answer lists open bookings the new dates no longer cover. */
    @PutMapping("/{id}/documents")
    public com.carrental.modules.operation.service.VehicleDocumentsService.Result documents(@AuthenticationPrincipal Actor actor, @PathVariable String id,
                                        @RequestBody VehicleService.DocumentsInput input) {
        return documents.update(actor, id, input);
    }
    @GetMapping("/documents")
    public List<VehicleService.DocumentStatus> documentOverview(@AuthenticationPrincipal Actor actor) {
        return vehicles.documents(actor);
    }
    @GetMapping("/{id}/transfers")
    public List<VehicleService.Transfer> transferHistory(@AuthenticationPrincipal Actor actor, @PathVariable String id) {
        return vehicles.transfers(actor, id);
    }
    @PostMapping("/{id}/spec-correction")
    public VehicleService.View correct(@AuthenticationPrincipal Actor actor, @PathVariable String id,
                                      @RequestBody VehicleService.CorrectionInput input) {
        return corrections.correct(actor, id, input);
    }
    @GetMapping("/{id}/spec-corrections")
    public List<VehicleService.SpecCorrection> history(@AuthenticationPrincipal Actor actor, @PathVariable String id) {
        return vehicles.corrections(actor, id);
    }
}
