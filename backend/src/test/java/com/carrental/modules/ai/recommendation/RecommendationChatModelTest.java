package com.carrental.modules.ai.recommendation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.carrental.modules.booking.service.VehicleSearchService;
import com.carrental.modules.vehicle.service.VehicleService;
import com.carrental.security.Actor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * RT-CHAT-MODEL-SEATS (Codex review): the model asked for in the chat is placed first before the results are cut to
 * twenty, so a free car of that model is not dropped for cheaper ones; the free-car list for a group is most seats first.
 */
class RecommendationChatModelTest {
    static final Actor RENTER = new Actor("u1", "USER", "Renter");

    static VehicleSearchService.Item item(String id, String name, int seats, long rental) {
        var view = new VehicleService.View(id, name, "plate-" + id, "b", "c", "dn", "dn", seats, "AUTO", rental / 3, "ACTIVE",
            "", 0, List.of(), List.of(), Instant.EPOCH);
        return new VehicleSearchService.Item(view, 3, rental, 0, rental);
    }

    RecommendationService service(List<VehicleSearchService.Item> items) {
        var search = mock(VehicleSearchService.class);
        when(search.search(any())).thenReturn(new VehicleSearchService.Result(Instant.EPOCH, null, null, "dn", "dn", 3, items));
        return new RecommendationService(search, Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneOffset.UTC), true);
    }

    static RecommendationModels.Request request() {
        return new RecommendationModels.Request("chat-test", new RecommendationModels.Criteria(LocalDate.of(2027, 1, 11),
            LocalDate.of(2027, 1, 14), "dn", "dn", null, null, new RecommendationModels.Preferences(null, List.of())));
    }

    @Test
    void theModelAskedForSurvivesTheCutToTwenty() {
        var items = new ArrayList<VehicleSearchService.Item>();
        for (int i = 0; i < 25; i++) items.add(item(String.format("a%02d", i), "Hyundai Accent", 5, 1_500_000 + i));
        items.add(item("x1", "Mitsubishi Xpander", 7, 2_550_000));
        var plain = service(items).recommendChat(RENTER, request(), false);
        assertEquals(20, plain.results().size());
        assertTrue(plain.results().stream().noneMatch(r -> r.vehicleId().equals("x1")), "without a model the dearest is cut");
        var asked = service(items).recommendChat(RENTER, request(), false, "Mitsubishi Xpander");
        assertEquals(20, asked.results().size());
        assertEquals("x1", asked.results().get(0).vehicleId());
        assertEquals("a00", asked.results().get(1).vehicleId(), "the rest keep the rental order");
    }

    @Test
    void freeCarsForAGroupAreMostSeatsFirstThenTheLowestRental() {
        var free = service(List.of(item("v1", "Toyota Vios", 5, 1_950_000), item("v2", "Mitsubishi Xpander", 7, 2_550_000),
            item("v3", "Hyundai Accent", 5, 1_800_000))).chatAvailable(RENTER, request());
        assertEquals(List.of("v2", "v3", "v1"), free.stream().map(RecommendationModels.Item::vehicleId).toList());
        assertTrue(free.stream().allMatch(i -> i.reasonCodes().isEmpty()));
    }
    @Test
    void theChatCatalogWithAPickupBranchPricesOnlyTheCarsNowThere() {
        var search = mock(VehicleSearchService.class);
        var dn = new VehicleService.View("dn1", "Ford Everest", "p1", "b", "suv", "dn", "dn", 7, "AUTO", 1_400_000, "ACTIVE",
            "", 0, List.of(), List.of(), Instant.EPOCH);
        var moved = new VehicleService.View("dn2", "Ford Territory", "p2", "b", "suv", "dn", "hcm", 5, "AUTO", 1_300_000, "ACTIVE",
            "", 0, List.of(), List.of(), Instant.EPOCH);
        var hcm = new VehicleService.View("hcm1", "Toyota Vios", "p3", "b", "sedan", "hcm", "hcm", 5, "AUTO", 650_000, "ACTIVE",
            "", 0, List.of(), List.of(), Instant.EPOCH);
        when(search.activeCatalog()).thenReturn(List.of(dn, moved, hcm));
        var service = new RecommendationService(search, Clock.fixed(Instant.parse("2026-12-07T03:00:00Z"), ZoneOffset.UTC), true);
        assertEquals(List.of("dn1"), service.chatCatalog(RENTER, 3_000_000, false, 4, "dn").stream()
            .map(RecommendationService.CatalogPrice::vehicleId).toList(), "the current branch counts, not the home branch");
        assertEquals(List.of("dn2", "hcm1"), service.chatCatalog(RENTER, 3_000_000, false, 4, "hcm").stream()
            .map(RecommendationService.CatalogPrice::vehicleId).toList());
        assertEquals(List.of(), service.chatCatalog(RENTER, 3_000_000, false, 4, "hn"));
        assertEquals(List.of("dn1", "dn2", "hcm1"), service.chatCatalog(RENTER, 3_000_000, false, 4).stream()
            .map(RecommendationService.CatalogPrice::vehicleId).toList(), "no branch keeps the whole catalog");
    }
}
