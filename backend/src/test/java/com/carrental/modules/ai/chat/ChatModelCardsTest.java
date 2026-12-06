package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.recommendation.RecommendationService.CatalogModel;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * RT-CHAT-MODEL-CARDS (owner 04/12/2026): before the trip is known, the cars of the model asked for, or the models KDrive
 * has instead, come back as catalog cards that link to the website; no calendar is claimed.
 */
class ChatModelCardsTest {
    static final List<CatalogModel> CATALOG = List.of(
        new CatalogModel("e2", "Ford Everest", "suv", 7, "AUTO", 1_500_000),
        new CatalogModel("e1", "Ford Everest", "suv", 7, "AUTO", 1_400_000),
        new CatalogModel("v1", "Toyota Vios", "sedan", 5, "AUTO", 650_000),
        new CatalogModel("x1", "Mitsubishi Xpander", "mpv", 7, "AUTO", 900_000),
        new CatalogModel("a1", "Hyundai Accent", "sedan", 5, "MANUAL", 600_000));

    @Test
    void theModelAskedForGivesItsOwnCarsCheapestFirst() {
        var asked = ChatVehicleModels.asked("KDrive có mẫu Ford Everest không", CATALOG);
        var cards = ChatVehicleSearch.modelCards(asked, null, CATALOG);
        assertEquals(List.of("e1", "e2"), cards.stream().map(ChatVehicleSearch.Card::vehicleId).toList());
        assertEquals(List.of("CATALOG_PRICE", "MODEL_MATCH"), cards.get(0).reasonCodes());
        assertEquals(1_400_000L, cards.get(0).dailyPrice());
        assertNull(cards.get(0).affordableDays(), "no budget was given");
    }

    @Test
    void aModelKdriveLacksGivesTheModelsItHasForTheParty() {
        var asked = ChatVehicleModels.asked("Có Kia Morning không", CATALOG);
        assertFalse(asked.inCatalog());
        var forSix = ChatVehicleSearch.modelCards(asked, 6, CATALOG);
        assertEquals(List.of("Ford Everest", "Mitsubishi Xpander"), forSix.stream().map(ChatVehicleSearch.Card::vehicleName).toList(),
            "only cars seating the party, one per model");
        assertTrue(forSix.stream().allMatch(c -> c.reasonCodes().equals(List.of("CATALOG_PRICE", "SIMILAR_MODEL"))));
        assertEquals(ChatVehicleSearch.MAX_CARDS, ChatVehicleSearch.modelCards(asked, null, CATALOG).size());
    }

    @Test
    void noModelAskedGivesNoCards() {
        assertEquals(List.of(), ChatVehicleSearch.modelCards(null, 4, CATALOG));
    }
}
