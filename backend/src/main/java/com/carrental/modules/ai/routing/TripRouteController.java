package com.carrental.modules.ai.routing;

import com.carrental.security.Actor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai/trip-routes/suggest")
public class TripRouteController {
    public record Request(@Size(max = 36) String bookingId, @Size(max = 36) String pickupBranchId, @Size(max = 36) String returnBranchId,
                          LocalDate date, @Size(max = TripRouteService.MAX_STOPS) List<@Size(max = 36) String> stopIds,
                          @Size(max = 5) String departureTime) {}
    private final TripRouteService service;
    public TripRouteController(TripRouteService service) { this.service = service; }
    @PostMapping public TripRouteService.Plan suggest(@AuthenticationPrincipal Actor actor, @Valid @RequestBody Request request) {
        return service.suggest(actor, new TripRouteService.Request(request.bookingId(), request.pickupBranchId(), request.returnBranchId(),
            request.date(), request.stopIds(), request.departureTime()));
    }
}
