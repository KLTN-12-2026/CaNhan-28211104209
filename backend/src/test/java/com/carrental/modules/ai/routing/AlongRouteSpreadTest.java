package com.carrental.modules.ai.routing;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.location.service.LocationService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P7b: the places the chat lists along a route are spread over its length, at most five, in route order. */
class AlongRouteSpreadTest {
    static TripRouteService.Near near(String id, double offKm, double alongKm) {
        var view = new LocationService.PublicView(id, "c", "Tham quan", id, BigDecimal.ONE, BigDecimal.ONE);
        return new TripRouteService.Near(view, new OsrmRoutingClient.Point(1, 1), offKm, alongKm);
    }

    static List<String> ids(List<TripRouteService.Near> chosen) { return chosen.stream().map(n -> n.item().id()).toList(); }

    @Test
    void manyPlacesAtTheStartDoNotCrowdOutTheRestOfTheRoute() {
        var near = new ArrayList<TripRouteService.Near>();
        for (int i = 0; i < 8; i++) near.add(near("city" + i, 0.1 * i, 1 + i));   // eight places in the first 10 km
        near.add(near("pass", 3.0, 30));
        near.add(near("lagoon", 2.0, 50));
        near.add(near("park", 4.5, 70));
        near.add(near("tomb", 1.0, 95));
        var chosen = TripRouteService.spread(near, 100, 5);
        assertEquals(List.of("city0", "pass", "lagoon", "park", "tomb"), ids(chosen), "one per stretch, closest to the road, route order");
    }

    @Test
    void spareSlotsGoToTheNextClosestPlacesAndNeverExceedTheLimit() {
        var chosen = TripRouteService.spread(List.of(near("a", 0.5, 5), near("b", 0.2, 6), near("c", 4.0, 7), near("d", 1.0, 90)), 100, 5);
        assertEquals(List.of("a", "b", "c", "d"), ids(chosen));
        var many = new ArrayList<TripRouteService.Near>();
        for (int i = 0; i < 20; i++) many.add(near("p" + i, i % 5, i * 5));
        assertEquals(5, TripRouteService.spread(many, 100, 5).size());
        assertEquals(List.of(), TripRouteService.spread(List.of(), 100, 5));
    }

    @Test
    void aZeroLengthRouteStillKeepsTheClosestPlaces() {
        assertEquals(List.of("x", "y"), ids(TripRouteService.spread(List.of(near("y", 2, 0), near("x", 1, 0)), 0, 5)));
    }
}
