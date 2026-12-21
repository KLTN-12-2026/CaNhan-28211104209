package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** P8: quality wishes read from the customer's words; three map to approved tags, a few are only named as not sorted. */
class ChatQualityWishesTest {
    static final String FUEL = ChatQualityWishes.FUEL, SEATS = ChatQualityWishes.SEATS, TRUNK = ChatQualityWishes.TRUNK;

    @Test
    void theOwnersExampleReadsFuelAndSeatsAndNamesTheRideWishAsNotSorted() {
        var r = ChatQualityWishes.read("tôi muốn thuê 1 xe 4 chỗ để đi vào Tp HCM , xe phải tiết kiệm nhiên liệu và ghế ngồi êm ái , "
            + "chạy xe trên đường không quá sóc");
        assertEquals(List.of(FUEL, SEATS), r.tags());
        assertEquals(List.of("chạy êm, ít xóc"), r.unsupported());
    }

    @Test
    void otherWordingsWithAndWithoutAccents() {
        assertEquals(List.of(FUEL), ChatQualityWishes.read("xe nao it hao xang mot chut").tags());
        assertEquals(List.of(FUEL), ChatQualityWishes.read("cần xe đỡ tốn nhiên liệu").tags());
        assertEquals(List.of(SEATS), ChatQualityWishes.read("muốn xe rộng rãi, đi xa không mỏi").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("nhà mình mang nhiều hành lý").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("cop to de cho duoc vali").tags());
        assertEquals(List.of("động cơ mạnh", "xe đời mới"), ChatQualityWishes.read("muốn xe máy khỏe, đời mới").unsupported());
    }

    @Test
    void declinedWishesAndOrdinaryWordsAreNotRead() {
        assertEquals(List.of(), ChatQualityWishes.read("không cần cốp rộng đâu, tiết kiệm chi phí là được").tags());
        assertEquals(List.of(SEATS), ChatQualityWishes.read("khỏi cần tiết kiệm xăng, chỉ cần ghế êm").tags());
        for (String m : List.of("cho mình thuê xe 7 chỗ", "đổi ngày trả sang 27/10", "ghế trẻ em có không", "phí đổ xăng bao nhiêu"))
            assertFalse(ChatQualityWishes.read(m).any(), m);
        assertEquals(List.of(), ChatQualityWishes.read("ghế ngồi êm ái").unsupported(), "a seat wish is not also a ride wish");
    }

    @Test
    void wishPhrasesAreBlankedSoTheyDoNotNegateAPlace() {
        assertEquals("tim xe nhan tai da nang", ChatQualityWishes.withoutWishes("Tìm xe nhận tại Đà Nẵng, chạy êm không xóc"));
        assertEquals("khong nhan tai da nang", ChatQualityWishes.withoutWishes("không nhận tại Đà Nẵng"), "a real negation stays");
        assertNull(ChatQualityWishes.withoutWishes(null));
    }

    // NEWFEATURES F3: when a model was asked for and is booked, a tagged alternative beats a closer price.
    @Test
    void afterTheModelAskedForTaggedCarsComeBeforeACloserPrice() {
        var catalog = List.of(new com.carrental.modules.ai.recommendation.RecommendationService.CatalogModel("m", "Mazda 3", "sedan", 5, "AUTO", 800_000),
            new com.carrental.modules.ai.recommendation.RecommendationService.CatalogModel("near", "Kia K3", "sedan", 5, "AUTO", 790_000),
            new com.carrental.modules.ai.recommendation.RecommendationService.CatalogModel("tagged", "Honda City", "sedan", 5, "AUTO", 600_000));
        var near = new com.carrental.modules.ai.recommendation.RecommendationModels.Item("near", "Kia K3", 5, "AUTO", 3, 2_370_000, 0, 2_370_000, 0, List.of());
        var tagged = new com.carrental.modules.ai.recommendation.RecommendationModels.Item("tagged", "Honda City", 5, "AUTO", 3, 1_800_000, 0, 1_800_000, 0,
            List.of(ChatVehicleSearch.QUALITY_CODE + FUEL));
        var asked = new ChatVehicleModels.Asked("Mazda 3", "Mazda 3", 0);
        assertEquals(List.of("tagged", "near"), ChatVehicleSearch.ordered(List.of(near, tagged), asked, catalog).stream()
            .map(i -> i.vehicleId()).toList());
        assertEquals(List.of("near", "tagged"), ChatVehicleSearch.ordered(List.of(near, new com.carrental.modules.ai.recommendation.RecommendationModels.Item("tagged", "Honda City", 5, "AUTO", 3, 1_800_000, 0, 1_800_000, 0, List.of())), asked, catalog).stream()
            .map(i -> i.vehicleId()).toList(), "without a tag the closer price still comes first");
    }

    // NEWFEATURES F4 and the session: a declined wish takes its "không cần" with it and leaves the search.
    @Test
    void aDeclinedWishIsRemovedWithItsNegationAndLeavesTheSearch() {
        assertEquals("thue xe o da nang", ChatQualityWishes.withoutWishes("thuê xe ở Đà Nẵng, không cần cốp rộng"));
        assertEquals("thue xe o da nang", ChatQualityWishes.withoutWishes("thuê xe ở Đà Nẵng, không muốn tốn xăng"));
        assertEquals(List.of(FUEL), ChatQualityWishes.read("không muốn tốn xăng").tags(), "not spending fuel is the fuel wish itself");
        var r = ChatQualityWishes.read("thôi không cần cốp rộng nữa, vẫn cần tiết kiệm xăng");
        assertEquals(List.of(FUEL), r.tags());
        assertEquals(List.of(TRUNK), r.declined());
        assertEquals(List.of(FUEL), ChatQualityWishes.merged(List.of(TRUNK), r.tags(), r.declined()));
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("không muốn cốp rộng").declined());
        assertEquals(List.of(), ChatQualityWishes.read("không muốn cốp rộng").tags());
    }

    // P8-RULES: more everyday wordings, each with its own part of the message.
    @Test
    void everydayWordingsOfTheThreeWishes() {
        assertEquals(List.of(FUEL), ChatQualityWishes.read("xe nào không ngốn xăng vậy").tags());
        assertEquals(List.of(FUEL), ChatQualityWishes.read("muốn đỡ tiền nhiên liệu khi đi xa").tags());
        assertEquals(List.of(FUEL), ChatQualityWishes.read("chọn mẫu có mức tiêu hao thấp").tags());
        assertEquals(List.of(FUEL), ChatQualityWishes.read("đừng đưa con xe nào ăn xăng quá").tags());
        assertEquals(List.of(SEATS), ChatQualityWishes.read("ghế phải mềm một chút").tags());
        assertEquals(List.of(SEATS), ChatQualityWishes.read("ông bà ngồi lâu cần đỡ mỏi lưng").tags());
        assertEquals(List.of(SEATS), ChatQualityWishes.read("hàng ghế sau rộng chân một chút").tags());
        assertEquals(List.of(SEATS), ChatQualityWishes.read("ghế đừng chật quá").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("cần cốp bự").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("khoang hành lý lớn một chút").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("đừng lấy xe cốp nhỏ").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("cốp phải chứa được nhiều đồ").tags());
        assertEquals(List.of(FUEL, SEATS, TRUNK), ChatQualityWishes.read("ít hao xăng, ghế mềm và cốp to").tags());
    }

    @Test
    void aDeclineCountsOnlyInItsOwnPartAndADoubleNegationIsAWish() {
        var r = ChatQualityWishes.read("cốp to giúp mình, còn ghế rộng thì không cần");
        assertEquals(List.of(TRUNK), r.tags());
        assertEquals(List.of(SEATS), r.declined());
        assertEquals(List.of(FUEL), ChatQualityWishes.read("bỏ tiêu chí tiết kiệm xăng nhé").declined());
        assertEquals(List.of(), ChatQualityWishes.read("bỏ tiêu chí tiết kiệm xăng nhé").tags());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("cốp rộng thì khỏi").declined());
        assertEquals(List.of(FUEL), ChatQualityWishes.read("không cần xe ít hao xăng").declined());
        assertEquals(List.of(SEATS, TRUNK), ChatQualityWishes.read("ghế êm với cốp lớn, cả hai đều không cần").declined());
        assertEquals(List.of(TRUNK), ChatQualityWishes.read("không phải không cần cốp rộng đâu").tags());
    }

    @Test
    void otherQualityWishesAreNamedAndQuestionsAboutWordsAreNotWishes() {
        assertEquals(List.of("cách âm, yên tĩnh"), ChatQualityWishes.read("muốn xe cách âm tốt").unsupported());
        assertEquals(List.of("điều hòa mát", "cửa sổ trời"), ChatQualityWishes.read("điều hòa thật mát, có cửa sổ trời").unsupported());
        assertEquals(List.of("chạy êm, ít xóc"), ChatQualityWishes.read("cần giảm xóc tốt").unsupported());
        assertEquals(List.of("cốp điện"), ChatQualityWishes.read("thích cốp điện").unsupported());
        assertEquals(List.of(), ChatQualityWishes.read("thích cốp điện").tags(), "how the trunk opens is not its size");
        assertEquals(List.of(), ChatQualityWishes.read("không cần cách âm").unsupported(), "a declined other wish is not named");
        assertFalse(ChatQualityWishes.read("cốp rộng nghĩa là gì vậy").any());
        assertFalse(ChatQualityWishes.read("tháng trước thuê xe hao xăng quá").any(), "a past complaint is not a wish");
        assertFalse(ChatQualityWishes.read("ghế xe hôm qua màu đen nhỉ").any());
        // C-CHAT-COLOUR (lecturer question 15/12/2026): a colour after the size or gearbox of the car is named, not dropped.
        for (String text : List.of("tôi muốn thuê xe 4 chỗ màu đỏ", "cần xe 7 chỗ màu trắng", "xe số tự động màu đen",
                "thuê 5 chỗ màu bạc ở đà nẵng", "xe màu xanh nhé"))
            assertEquals(List.of("màu xe"), ChatQualityWishes.read(text).unsupported(), text);
        assertEquals(List.of(), ChatQualityWishes.read("không cần xe 4 chỗ màu đỏ").unsupported(), "a declined colour is not named");
        assertFalse(ChatQualityWishes.read("xe 4 chỗ hôm qua màu đỏ đẹp nhỉ").any(), "a remark about a past car is not a wish");
        assertEquals(List.of("màu xe"), ChatQualityWishes.read("tôi muốn thuê xe 4 chỗ màu ghi").unsupported());
        for (String text : List.of("tôi muốn thuê xe 4 chỗ mẫu đó", "Tôi muốn thuê xe 4 chỗ Mẫu đó", "cho mình xe mẫu đó nhé",
                "cho mình xe mẫu này", "cho mình xe mẫu mới", "Xe Mẫu Vios nhé"))
            assertEquals(List.of(), ChatQualityWishes.read(text).unsupported(), "\"mẫu đó\" is a model, not red: " + text);
        assertEquals(List.of(), ChatQualityWishes.read("hôm qua tôi thuê xe 4 chỗ màu đỏ").unsupported(), "a past trip is not a wish");
        assertEquals(List.of(), ChatQualityWishes.read("Cần xe 4 chỗ màu đỏ. Thôi không cần xe 4 chỗ màu đỏ nữa.").unsupported(),
            "a colour taken back later is not named");
        assertEquals(List.of("màu xe"), ChatQualityWishes.read("Không cần xe 4 chỗ màu đỏ. À cần xe 4 chỗ màu đỏ.").unsupported(),
            "the last word stands");
        assertEquals("thue xe o da nang mau ngay 20 12 2026", ChatQualityWishes.withoutWishes("thuê xe ở Đà Nẵng · mẫu ngày 20/12/2026"),
            "a \"mẫu\" not followed by a colour word is left as written (a branch name may hold it)");
        assertEquals("thue xe o hue", ChatQualityWishes.withoutWishes("thuê xe ở Huế, cốp to nhưng không cần ghế êm"));
    }

    // P8-MODEL, after the 13/12 review: a reading from the model decides every tag, "no wish" included; with no reading
    // the rules decide. An outside wish keeps the rules' approved name, otherwise a general one, never the model's words.
    @Test
    void theModelsReadingDecidesAndTheRulesOnlyStandInWhenThereIsNone() {
        assertEquals(List.of(), ChatQualityWishes.read("legroom thoải mái nha").tags(), "the rules alone miss this wording");
        var rules = ChatQualityWishes.read("cần cốp rộng, không cần ghế êm");
        assertEquals(List.of(TRUNK), rules.tags());
        assertSame(rules, ChatQualityWishes.combine(rules, null), "no reading from the model: the rules decide");
        var both = ChatQualityWishes.combine(rules, new ChatContract.Quality(List.of(FUEL), List.of(TRUNK), false));
        assertEquals(List.of(FUEL), both.tags());
        assertEquals(List.of(TRUNK), both.declined(), "the seats decline the model did not give is not added from the rules");

        String story = "Tìm xe cho chuyến này. Lần trước tôi thuê xe có cốp rộng và camera.";
        assertEquals(List.of(TRUNK), ChatQualityWishes.read(story).tags(), "the rules take the story for a wish");
        var calm = ChatQualityWishes.combine(ChatQualityWishes.read(story), new ChatContract.Quality(List.of(), List.of(), false));
        assertEquals(List.of(), calm.tags(), "the model read a story: no tag");
        assertEquals(List.of(), calm.unsupported(), "and no outside wish to report");

        var none = ChatQualityWishes.combine(ChatQualityWishes.read("tìm xe ở Huế"), new ChatContract.Quality(List.of(SEATS), List.of(), true));
        assertEquals(List.of(SEATS), none.tags());
        assertEquals(List.of(ChatQualityWishes.OTHER_WISHES), none.unsupported(), "the model's own words are never shown");
        var named = ChatQualityWishes.combine(ChatQualityWishes.read("muốn xe cách âm"), new ChatContract.Quality(List.of(), List.of(), true));
        assertEquals(List.of("cách âm, yên tĩnh"), named.unsupported(), "a wish the rules can name keeps its name");
    }

    // Re-review 13/12: a tag the model puts in both lists goes through the real contract as unsure, and the rules decide
    // it; the session then drops a kept tag the customer declined.
    @Test
    void aTagTheModelBothWantsAndDeclinesIsLeftToTheRules() throws Exception {
        var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
            "{\"qualityWanted\":[\"Cốp rộng\",\"Tiết kiệm nhiên liệu\"],\"qualityDeclined\":[\"Cốp rộng\"],\"qualityOther\":false}");
        var model = ChatContract.quality(node);
        assertEquals(List.of(FUEL), model.wanted());
        assertEquals(List.of(), model.declined());
        assertEquals(List.of(TRUNK), model.unsure());
        var read = ChatQualityWishes.combine(ChatQualityWishes.read("Không cần cốp rộng nữa, tiết kiệm xăng là được"), model);
        assertEquals(List.of(FUEL), read.tags());
        assertEquals(List.of(TRUNK), read.declined(), "the rules read the decline the model left unsure");
        assertEquals(List.of(FUEL), ChatQualityWishes.merged(List.of(TRUNK), read.tags(), read.declined()));
        var wants = ChatQualityWishes.combine(ChatQualityWishes.read("vẫn cần cốp rộng nha"), model);
        assertEquals(List.of(FUEL, TRUNK), wants.tags());
    }

    // Re-review 13/12: "cả hai đều không cần" declines what it refers to, but a later part opened with "nhưng / vẫn cần"
    // decides for itself; without such an opening the decline still covers the parts after it.
    @Test
    void aDeclineOfBothStopsAtALaterButPart() {
        var r = ChatQualityWishes.read("Ghế êm và cốp rộng, cả hai đều không cần, nhưng vẫn cần cốp rộng.");
        assertEquals(List.of(TRUNK), r.tags());
        assertEquals(List.of(SEATS), r.declined());
        var forward = ChatQualityWishes.read("Cả hai đều không cần: ghế êm và cốp rộng.");
        assertEquals(List.of(), forward.tags());
        assertEquals(List.of(SEATS, TRUNK), forward.declined());
    }

    // Review 13/12: the customer's last word on a tag stands, both ways, in one message.
    @Test
    void theLastWordOnATagInOneMessageStands() {
        var dropped = ChatQualityWishes.read("Cần cốp rộng. Thôi không cần cốp rộng nữa.");
        assertEquals(List.of(), dropped.tags());
        assertEquals(List.of(TRUNK), dropped.declined());
        var back = ChatQualityWishes.read("Không cần cốp rộng. À mà thôi, cần cốp rộng nha.");
        assertEquals(List.of(TRUNK), back.tags());
        assertEquals(List.of(), back.declined());
        assertEquals(List.of(), ChatQualityWishes.merged(List.of(TRUNK), dropped.tags(), dropped.declined()),
            "a tag kept from the search is dropped by the last word");
    }

    @Test
    void keptTagsMergeWithNewOnesInTheApprovedOrderAndUnknownNamesAreDropped() {
        assertEquals(List.of(FUEL, TRUNK), ChatQualityWishes.merged(List.of(TRUNK, "Hack"), List.of(FUEL)));
        assertEquals(List.of(), ChatQualityWishes.merged(null, List.of()));
    }
}
