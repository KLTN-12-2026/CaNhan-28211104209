package com.carrental.modules.ai.itinerary.controller;

import com.carrental.modules.ai.itinerary.service.BranchArea;
import com.carrental.modules.branch.service.BranchService;
import com.carrental.modules.location.service.LocationService;
import com.carrental.security.Actor;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * C-ITIN-AREA: {@code GET /api/v1/ai/locations/near-branch/{branchId}} lists the active catalog places within the
 * sightseeing area of one ACTIVE branch with coordinates, nearest first. {@code GET /api/v1/ai/locations} still answers
 * with the whole catalog, unchanged. An unknown, inactive or unlocated branch is a 400 (BranchService).
 */
@RestController
@RequestMapping("/api/v1/ai/locations/near-branch")
public class ItineraryAreaController {
    private final LocationService locations;
    private final BranchService branches;

    public ItineraryAreaController(LocationService locations, BranchService branches) {
        this.locations = locations;
        this.branches = branches;
    }

    @GetMapping("/{branchId}")
    public List<LocationService.PublicView> area(@AuthenticationPrincipal Actor actor, @PathVariable String branchId) {
        var catalog = locations.activeCatalog(actor);
        return BranchArea.nearestFirst(branches.activeCoordinates(branchId), catalog);
    }
}
