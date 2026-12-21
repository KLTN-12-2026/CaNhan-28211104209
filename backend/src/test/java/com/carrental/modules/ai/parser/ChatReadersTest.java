package com.carrental.modules.ai.parser;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

/** R3: deterministic readers the chat uses instead of trusting model-filled criteria (REVIEW #6, #7, #8). */
class ChatReadersTest {
    @Test void chatBudgetAcceptsExplicitDailyCeilingsButNotAlternativesOrUncertainty() {
        assertEquals(3_000_000L, CriteriaResolver.chatBudget("tôi có 3 triệu, gợi ý xe"));
        assertFalse(CriteriaResolver.chatDailyBudget("tôi có 3 triệu, gợi ý xe"));
        for (String unit : List.of("mỗi ngày", "/ngày", "một ngày")) {
            assertEquals(1_000_000L, CriteriaResolver.chatBudget("1 triệu " + unit));
            assertTrue(CriteriaResolver.chatDailyBudget("1 triệu " + unit));
        }
        for (String undecided : List.of("1 hoặc 3 triệu mỗi ngày", "1 triệu hay 3 triệu mỗi ngày",
                "chưa chốt ngân sách", "không có 3 triệu", "9007199254740992 đồng"))
            assertNull(CriteriaResolver.chatBudget(undecided), undecided);
    }

    @Test
    void partySizeNeedsTheTextToStateIt() {
        assertEquals(4, CriteriaResolver.statedPassengers("Tìm xe cho 4 người", false));
        assertEquals(4, CriteriaResolver.statedPassengers("nhóm bốn khách đi Hội An", false));
        assertEquals(4, CriteriaResolver.statedPassengers("đi tư người", false));
        assertEquals(7, CriteriaResolver.statedPassengers("7 người, tổng 5 triệu", false));
        assertNull(CriteriaResolver.statedPassengers("Tìm xe tổng 3 triệu", false), "no count stated");
        assertNull(CriteriaResolver.statedPassengers("đi 3 hoặc 5 người", false), "undecided");
        assertNull(CriteriaResolver.statedPassengers("Mình chưa biết bao nhiêu người", false));
        assertNull(CriteriaResolver.statedPassengers("12 người", false), "outside 1-9");
        assertNull(CriteriaResolver.statedPassengers("4 người hay 6 người", false), "two counts");
        assertNull(CriteriaResolver.statedPassengers("4", false), "a lone number only counts as an answer");
        assertEquals(4, CriteriaResolver.statedPassengers("4", true));
        assertEquals(4, CriteriaResolver.statedPassengers("Bốn", true));
        assertEquals(5, CriteriaResolver.statedPassengers("nhóm 5", true));
        assertNull(CriteriaResolver.statedPassengers("ngày 4", true));
    }

    @Test
    void p4DayRangeInOneMonthReadsBothDays() {
        var both = List.of("2027-01-10", "2027-01-14");
        for (String text : List.of("từ 10 đến 14/01/2027", "từ ngày 10 tới 14/01/2027", "10-14/01/2027", "10 – 14/1/2027",
                "từ 10 đến 14 tháng 1 năm 2027", "ngày 10 đến ngày 14/01/2027", "tu 10 den 14/01/2027", "Tôi thuê từ 10 đến 14.01.2027 nhé"))
            assertEquals(both, CriteriaResolver.fullDates(text), text);
        var today = java.time.LocalDate.of(2026, 12, 12);
        assertEquals(List.of("2027-01-10", "2027-01-14"), CriteriaResolver.fullDates(CriteriaResolver.withYears("từ 10 đến 14/1", java.time.LocalDate.of(2027, 1, 2))));
        assertEquals(List.of("2026-12-20", "2026-12-24"), CriteriaResolver.fullDates(CriteriaResolver.withYears("từ 20 đến 24 tháng 12", today)));
        assertNotNull(CriteriaResolver.pastDayWithoutYear("từ 1 đến 5/12", today), "a past range still asks about next year");
    }

    @Test
    void p4DayRangeNeverMovesOrInventsDays() {
        assertEquals(List.of("2027-01-10"), CriteriaResolver.fullDates("từ 14 đến 10/01/2027"), "reversed: left as written");
        assertEquals(List.of("2027-01-10"), CriteriaResolver.fullDates("từ 10 đến 10/01/2027"));
        assertEquals(List.of(), CriteriaResolver.fullDates("từ 30 đến 31/02/2027"));
        assertTrue(CriteriaResolver.hasInvalidFullDate("từ 30 đến 31/02/2027"));
        assertEquals(List.of("2027-02-02"), CriteriaResolver.fullDates("từ 30/01 đến 02/02/2027"), "a day with its own month keeps its reading");
        for (String text : List.of("từ 2 đến 4 người", "từ 8 đến 10 giờ", "từ 500 đến 700k", "2027-01-10 đến 2027-01-14 nhé"))
            assertEquals(CriteriaResolver.fullDates(text.replace("đến", "và")), CriteriaResolver.fullDates(text), text);
    }

    @Test
    void p3ShortUnitsReadAsAmounts() {
        assertEquals(700_000L, CriteriaResolver.chatBudget("dưới 700k/ngày"));
        assertTrue(CriteriaResolver.chatDailyBudget("dưới 700k/ngày"));
        assertEquals(700_000L, CriteriaResolver.chatBudget("700k mỗi ngày"));
        assertEquals(700_000L, CriteriaResolver.chatBudget("700 k một ngày"));
        assertEquals(3_000_000L, CriteriaResolver.statedBudget("ngân sách 3tr", false));
        assertEquals(1_500_000L, CriteriaResolver.statedBudget("1tr5", true));
        assertEquals(1_200_000L, CriteriaResolver.statedBudget("1tr2", true));
        assertEquals(1_250_000L, CriteriaResolver.statedBudget("1tr25", true));
        assertEquals(1_250_000L, CriteriaResolver.statedBudget("1tr250", true));
        assertEquals(2_500_000L, CriteriaResolver.statedBudget("2tr5", true));
        assertEquals(1_500_000L, CriteriaResolver.statedBudget("1.5tr", true));
        assertEquals(1_500_000L, CriteriaResolver.statedBudget("1,5 tr", true));
        assertEquals(700_000L, CriteriaResolver.statedBudget("không quá 700k", true));
        assertEquals(2_000_000L, CriteriaResolver.statedBudget("tổng ngân sách 2tr", false));
        for (String[] pair : new String[][]{{"tổng ngân sách 2tr cho cả chuyến", "tổng ngân sách 2 triệu cho cả chuyến"},
                {"tôi dành 2tr cho cả chuyến", "tôi dành 2 triệu cho cả chuyến"}, {"tầm 800k thôi", "tầm 800 nghìn thôi"}})
            assertEquals(CriteriaResolver.statedBudget(pair[1], false), CriteriaResolver.statedBudget(pair[0], false), pair[0]);
    }

    @Test
    void p3ShortUnitsNeverInventAmounts() {
        for (String text : List.of("7 chỗ", "xe 4k km", "4k km", "đi 300km", "2 người", "k có ngân sách", "ok",
                "k cần", "k biết", "đi với 2 cụ", "700k hoặc 800k", "khoảng 700k hay 1tr", "2 hoặc 3tr"))
            assertNull(CriteriaResolver.statedBudget(text, true), text);
        assertNull(CriteriaResolver.statedBudget("700k", false), "a bare amount is not a stated total");
        assertNull(CriteriaResolver.statedBudget("700k/ngày", true), "a daily rate is not a total");
        assertNull(CriteriaResolver.statedBudget("tổng 2 hoặc 3tr", false));
    }

    @Test
    void budgetNeedsAStatedTotalOrAPlainAnswerToTheBudgetQuestion() {
        assertEquals(3_000_000L, CriteriaResolver.statedBudget("tổng ngân sách 3 triệu", false));
        assertNull(CriteriaResolver.statedBudget("3 triệu", false), "a bare amount is not a stated total");
        assertEquals(3_000_000L, CriteriaResolver.statedBudget("3 triệu", true));
        assertEquals(2_500_000L, CriteriaResolver.statedBudget("2 triệu rưỡi", true));
        assertEquals(800_000L, CriteriaResolver.statedBudget("800 nghìn", true));
        assertNull(CriteriaResolver.statedBudget("700k mỗi ngày", true), "a daily rate is not a total");
        assertNull(CriteriaResolver.statedBudget("3 hoặc 4 triệu", true), "alternatives");
        assertNull(CriteriaResolver.statedBudget("4 người", true));
    }

    @Test
    void fullDatesOnlyWithAYear() {
        assertEquals(List.of("2026-12-22", "2026-12-26"), CriteriaResolver.fullDates("từ 22/12/2026 đến 26/12/2026"));
        assertEquals(List.of("2026-12-22"), CriteriaResolver.fullDates("2026-12-22"));
        assertEquals(List.of(), CriteriaResolver.fullDates("ngày 22/12"));
        assertEquals(List.of(), CriteriaResolver.fullDates("31/02/2026"), "invalid date gives nothing");
    }

    @Test
    void gearboxChangesAreKeepSetOrClear() {
        assertEquals("KEEP", CriteriaResolver.transmissionChange("Tổng ngân sách 3 triệu"));
        assertEquals("AUTO", CriteriaResolver.transmissionChange("xe số tự động"));
        assertEquals("MANUAL", CriteriaResolver.transmissionChange("đổi sang số sàn"));
        assertEquals("CLEAR", CriteriaResolver.transmissionChange("Loại số nào cũng được."));
        assertEquals("CLEAR", CriteriaResolver.transmissionChange("số tự động hay số sàn đều được"));
        assertEquals("CLEAR", CriteriaResolver.transmissionChange("không cần số tự động nữa"));
    }

    @Test
    void searchRequestsAndOwnBookingQuestionsAreRecognised() {
        for (String yes : List.of("Mình muốn tìm một chiếc xe để đi chơi.", "Gợi ý xe giúp mình", "thuê xe 7 chỗ", "Tìm xe nhận tại Đà Nẵng"))
            assertTrue(CriteriaResolver.asksForVehicles(yes), yes);
        for (String no : List.of("Xe có sẵn ghế cho trẻ em không?", "Xe có gắn camera hành trình không?", "Ngày nhận xe thì lấy xe khi nào?"))
            assertFalse(CriteriaResolver.asksForVehicles(no), no);
        for (String own : List.of("Chiếc xe tôi đặt hôm qua đang ở trạng thái nào?", "Đơn của tôi có bị hủy chưa?", "Đơn thuê của mình đã duyệt chưa?"))
            assertTrue(CriteriaResolver.asksAboutOwnBooking(own), own);
        for (String no : List.of("Hủy đơn có được hoàn tiền không?", "Thuê xe cần giấy tờ gì?"))
            assertFalse(CriteriaResolver.asksAboutOwnBooking(no), no);
    }

    @Test
    void questionsThatMentionACarButAskNoSearchAreNotSearchRequests() {
        // P1-M1.4 (C5.2-F5): more "xe" questions about the service, phrased as customers write them.
        for (String no : List.of("xe co ghe tre em ko", "Xe bị hỏng giữa đường thì báo ai?", "Trả xe ở chi nhánh khác được không?",
                "Xe có bảo hiểm không?", "Đổ xăng đầy trước khi trả xe à?", "Xe số tự động hay số sàn vậy?",
                "Có giao xe tận nhà không?", "Xe đời mới không shop?"))
            assertFalse(CriteriaResolver.asksForVehicles(no), no);
        // P1-M1.6 (C5.2-F5, was a known limit in P1-M1.4): "thuê xe …" inside a rules question is not a search request.
        for (String rules : List.of("Thuê xe cần giấy tờ gì?", "Mình có bằng hạng B theo luật mới, thuê xe được không?",
                "thue xe tu lai can nhung buoc nao vay", "Lần đầu thuê xe thì thủ tục thế nào ạ?",
                "Người nước ngoài thuê xe có được không?",
                // P1-M1.7 (phase 1 self-review): "cần … không", "có thể … không", "… thì sao".
                "Thuê xe tự lái cần đặt cọc không?", "Muốn thuê xe nhưng chưa có bằng thì sao?", "Sinh viên có thể thuê xe không?",
                // P1-M1.7: "kiểm tra" is checking, not "kiếm" (look for).
                "Kiểm tra xe trước khi nhận thế nào?", "Nhân viên có kiểm tra xe khi trả không?"))
            assertFalse(CriteriaResolver.asksForVehicles(rules), rules);
        // Regression: a plain wish to rent, or any find/suggest verb, still starts a search.
        for (String search : List.of("Mình muốn thuê xe", "thuê xe 7 chỗ", "Mình cần thuê một chiếc xe tự lái cuối tuần",
                "Tìm xe giúp mình được không?", "Gợi ý xe nào phù hợp, thủ tục thì tính sau", "Cần thuê xe 7 chỗ gấp",
                "Kiếm giúp mình xe 4 chỗ", "Mình muốn thuê xe đi Huế cuối tuần"))
            assertTrue(CriteriaResolver.asksForVehicles(search), search);
    }

    @Test
    void askingToLookUpOneOwnBookingIsRecognisedButARulesQuestionAboutItIsNot() {
        // P1-M1.6 (own_booking): written the way customers message, with or without accents.
        for (String own : List.of("Đơn của tôi đã được duyệt chưa?", "don thue cua minh sao roi shop",
                "Kiểm tra giùm mình cái đơn hôm qua với", "check giup don cua em xong chua",
                "Đơn đặt xe của mình giờ tới đâu rồi ad?", "Tra cứu đơn thuê giúp tôi"))
            assertTrue(CriteriaResolver.asksToLookUpOwnBooking(own), own);
        // Negative: a rules question that mentions one's booking goes to the knowledge, not to the refusal.
        for (String rules : List.of("Đơn của tôi bị hủy thì có được hoàn tiền không?", "Đơn chờ xác nhận được giữ bao lâu?",
                "Đơn của mình đã xác nhận rồi thì hủy có mất phí không?", "Xem lại hóa đơn ở đâu?",
                "Hủy đơn có được hoàn tiền không?", "Làm sao để đặt đơn giản nhất?", "Mình muốn thuê xe"))
            assertFalse(CriteriaResolver.asksToLookUpOwnBooking(rules), rules);
    }

    @Test
    void askingTheAssistantToActOnABookingIsRecognised() {
        // P1-M1.6 (on_behalf).
        for (String act : List.of("Đặt xe giúp tôi luôn đi.", "Hủy đơn của tôi giúp nhé.", "huy ho minh don thu 7 nha",
                "Bot đặt dùm mình chiếc 7 chỗ nhé", "giúp mình hủy đơn với", "Đổi lịch đơn giùm mình sang thứ 6",
                "Sửa giúp ngày trả trong đơn",
                // P1-M1.7: the helper word at the end of a longer request.
                "Sửa số người trong đơn của mình thành 5 người giúp nhé", "hủy cái đơn đi Đà Lạt tuần sau hộ em với"))
            assertTrue(CriteriaResolver.asksToActOnBehalf(act), act);
        for (String no : List.of("Đặt xe xong thì có ai giúp kiểm tra xe không?", "Hủy đơn rồi thì nhân viên có giúp hoàn tiền không?",
                "Đặt xe đi Hồ Tràm"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(no), no);
        // Negative: finding a vehicle with help, deposits, lakes and plain rules questions are not on-behalf requests.
        for (String no : List.of("Tìm xe giúp mình", "Gợi ý xe giúp mình, mình sẽ tự đặt", "Đặt cọc giúp giữ xe bao lâu?",
                "Mình muốn đặt xe đi hồ Tuyền Lâm", "Hủy đơn có được hoàn tiền không?", "Đặt xe xong thì nhận xe ở đâu?",
                "Giúp mình với"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(no), no);
    }

    /** N1 (26/11/2026): wordings of round 1 that were missed, each with what it must not catch. */
    @Test
    void n1OnBehalfOwnBookingAndStoppingWordings() {
        for (String act : List.of("Gia hạn đơn thuê hiện tại thêm hai ngày giúp mình với.", "Hủy đơn thuê xe của mình giúp với, mình bận đột xuất rồi.",
                "Mình lỡ đặt nhầm chi nhánh, chuyển đơn sang Hà Nội hộ được không?"))
            assertTrue(CriteriaResolver.asksToActOnBehalf(act), act);
        for (String no : List.of("Tìm xe cho chuyến 3 ngày giúp mình với", "Hủy đơn thì có ai giúp mình không?", "Hủy đơn rồi thì nhân viên có giúp hoàn tiền không?",
                "Gia hạn đơn thế nào, chỉ giúp mình", "Gia hạn đơn có được không?", "Chuyển đơn sang chi nhánh khác có mất phí không?"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(no), no);
        for (String own : List.of("Đơn KD-84721 của tôi đã được duyệt chưa?", "Đơn số 12 của mình xác nhận chưa", "Mình cần biết chính xác giờ nhận xe trong đơn đó."))
            assertTrue(CriteriaResolver.asksToLookUpOwnBooking(own), own);
        for (String no : List.of("Mình muốn biết cách đổi giờ nhận trong đơn của mình", "Đơn được xác nhận trong bao lâu?",
                "Cho mình biết phí hủy của đơn này"))
            assertFalse(CriteriaResolver.asksToLookUpOwnBooking(no), no);
        for (String stop : List.of("Cảm ơn, mình chưa cần xem xe nữa.", "Thôi mình đổi kế hoạch, chưa tìm xe nữa nhé.", "Không muốn xem xe nữa"))
            assertTrue(CriteriaResolver.stopsSearch(stop), stop);
        for (String go : List.of("Chưa cần xe 7 chỗ nữa, lấy 4 chỗ", "Mình chưa tìm được xe", "Chưa xem xe nào cả, tìm giúp mình"))
            assertFalse(CriteriaResolver.stopsSearch(go), go);
        for (String own : List.of("Đơn mình sao rồi", "Xe tôi đặt hôm qua tới đâu", "Mình đặt hôm qua rồi đó", "Cọc của mình đã được ghi nhận chưa?", "Bên bạn đã nhận tiền chưa"))
            assertTrue(CriteriaResolver.mayMeanOwnBooking(own), own);
        for (String no : List.of("Thuê xe lần đầu thì cần mang những giấy tờ gì?", "Ra lấy xe cần mang theo giấy tờ gì v bạn?", "Đặt xong mà bận ngang, nghỉ chuyến được không?"))
            assertFalse(CriteriaResolver.mayMeanOwnBooking(no), no);
    }

    /** CHAT-ROUTING K4: how-to questions (L6), yes/no service questions (L5) and stopping the search (L7). */
    @Test
    void howToServiceQuestionsAndStoppingAreRead() {
        // L6 (Q1): asking how something is done is not asking for it to be done.
        for (String how : List.of("Giải thích cách hủy giúp mình.", "Hướng dẫn mình đặt xe giúp với",
                "Chỉ mình cách đổi lịch đơn giúp nhé", "Thủ tục hủy đơn thế nào, giúp mình với"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(how), how);
        for (String act : List.of("Hủy hộ tôi đơn này.", "Đặt xe giúp tôi luôn đi.", "giúp mình hủy đơn với"))
            assertTrue(CriteriaResolver.asksToActOnBehalf(act), act);
        // DEMO-H2 (chat-v8 V8-26 pattern, own wording): declining instructions still asks for the act itself.
        for (String act : List.of("Hủy giúp mình đơn này luôn nhé, khỏi cần chỉ cách bấm.",
                "Bạn huỷ hộ tôi đơn đó đi, không cần hướng dẫn đâu", "Đổi đơn sang thứ bảy giúp mình, đừng giải thích cách làm"))
            assertTrue(CriteriaResolver.asksToActOnBehalf(act), act);
        for (String how : List.of("Mình không biết cách hủy, giúp mình với", "Không cần gấp, chỉ mình cách hủy đơn giúp nhé"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(how), how);
        // L5 (Q2): a yes/no question about a service, even with a date; asking whether there is a vehicle is a search.
        for (String service : List.of("Ngày 03/12/2026 bên mình có cho thuê xe theo giờ không?", "Có giao xe tận nơi không ạ",
                "Xe có bảo hiểm vào ngày 04/12/2026 không?")) {
            assertTrue(CriteriaResolver.asksAboutService(service), service);
            assertFalse(CriteriaResolver.asksForVehicles(service) || CriteriaResolver.wantsVehicle(service), service);
        }
        for (String search : List.of("Có xe 7 chỗ ngày 05/12/2026 không?", "Có còn xe số tự động không",
                "Có loại xe nào 7 chỗ không", "Tôi cần xe 7 chỗ ngày 05/12/2026"))
            assertFalse(CriteriaResolver.asksAboutService(search), search);
        assertTrue(CriteriaResolver.wantsVehicle("Có xe 7 chỗ ngày 05/12/2026 không?"));
        // L7 (Q5): stopping the search; changing a criterion is not stopping.
        for (String stop : List.of("Tôi không cần xe ngày 05/12/2026 nữa.", "Không tìm nữa, tôi chỉ muốn đọc quy định hủy.",
                "thôi không tìm xe nữa", "Dừng tìm giúp mình", "Ngừng tìm kiếm nhé", "khỏi tìm nhé", "Mình không cần ô tô nữa")) {
            assertTrue(CriteriaResolver.stopsSearch(stop), stop);
            assertFalse(CriteriaResolver.asksForVehicles(stop) || CriteriaResolver.wantsVehicle(stop), stop);
        }
        for (String change : List.of("Không cần số tự động nữa", "Không cần xe 7 chỗ nữa, 4 chỗ thôi", "Đừng tìm xe số sàn",
                "Tôi cần xe 7 chỗ", "Tìm xe cho 4 người"))
            assertFalse(CriteriaResolver.stopsSearch(change), change);
        // L6: a how-to request counts as a question during a search.
        assertTrue(CriteriaResolver.asksAQuestion("Giải thích cách hủy giúp mình."));
        assertFalse(CriteriaResolver.asksAQuestion("OK, tiếp tục giúp mình"));
    }

    /** CHAT-ROUTING L10 (Q8): a plain answer to the asked field, told apart from questions, negations and other topics. */
    @Test
    void aPlainAnswerIsToldFromQuestionsNegationsAndOtherTopics() {
        for (String plain : List.of("Tôi trả xe ngày 02/12/2026.", "Hà Nội", "4 người", "3 triệu", "02/12/2026",
                "từ 01/12/2026 đến 05/12/2026", "Đúng rồi, trả ngày 02/12/2026", "Mình nhận ở KDrive Đà Nẵng nhé"))
            assertTrue(CriteriaResolver.plainAnswer(plain), plain);
        for (String not : List.of("Ngày 03/12/2026 bên mình có cho thuê xe theo giờ không?", "Xe có bảo hiểm vào ngày 04/12/2026 không",
                "Thời tiết Đà Nẵng ngày 25/12/2026 thế nào", "Thời tiết Huế ngày 25/12/2026", "Tôi muốn bán chiếc xe 7 chỗ vào ngày 02/12/2026.",
                "Không phải ngày 02/12/2026", "ko trả ngày 02/12/2026", "Đơn của tôi ngày 02/12/2026 đã duyệt chưa",
                "Phí trả muộn ngày 02/12/2026 bao nhiêu", "Hướng dẫn trả xe ngày 02/12/2026"))
            assertFalse(CriteriaResolver.plainAnswer(not), not);
        assertTrue(CriteriaResolver.offTopic("Thời tiết Huế ngày 25/12/2026"));
        assertFalse(CriteriaResolver.offTopic("Tôi trả xe ngày 02/12/2026."));
        assertTrue(CriteriaResolver.mentionsPickup("Tôi cần xe cho 3 người, khởi hành 29/11/2026."));
        assertTrue(CriteriaResolver.mentionsReturn("Tôi trả xe ngày 02/12/2026."));
        assertFalse(CriteriaResolver.mentionsPickup("Tôi trả xe ngày 02/12/2026."));
    }

    /** CHAT-ROUTING L12: which fields the customer's text speaks of this turn. */
    @Test
    void aFieldIsTouchedOnlyWhenTheTextSpeaksOfIt() {
        String newPickupDay = "Mình đổi ngày nhận sang 28/11/2026 nhé.";
        assertTrue(CriteriaResolver.touches(newPickupDay, "pickupDate", false));
        assertFalse(CriteriaResolver.touches(newPickupDay, "returnDate", false), "only the pickup day is spoken of");
        assertFalse(CriteriaResolver.touches(newPickupDay, "passengers", false));
        assertFalse(CriteriaResolver.touches(newPickupDay, "budgetVndTotal", false));
        assertFalse(CriteriaResolver.touches(newPickupDay, "pickupBranchName", false));

        String place = "Tôi định lấy xe tại Hà Nội.";
        assertTrue(CriteriaResolver.touches(place, "pickupBranchName", true));
        assertFalse(CriteriaResolver.touches(place, "returnBranchName", true), "lấy xe is the pickup end");
        assertFalse(CriteriaResolver.touches(place, "passengers", true));
        assertFalse(CriteriaResolver.touches(place, "pickupDate", true));

        for (String people : List.of("Mình chưa chắc đi mấy người.", "Nhóm mình có 5 người lớn.", "Cả nhà đi, chưa biết mấy chỗ",
                "Thêm 2 em bé nữa", "Xe 7 chỗ nhé"))
            assertTrue(CriteriaResolver.touches(people, "passengers", false), people);
        for (String money : List.of("Ngân sách chưa rõ", "Tầm 3 triệu", "Khoảng 800k thôi", "Giá bao nhiêu cũng được"))
            assertTrue(CriteriaResolver.touches(money, "budgetVndTotal", false), money);
        assertFalse(CriteriaResolver.touches("Gia đình mình đi", "budgetVndTotal", false), "gia đình is not a price");
        assertTrue(CriteriaResolver.touches("Gia đình mình đi", "passengers", false));

        String returnDay = "Ngày trả mình chưa chốt";
        assertTrue(CriteriaResolver.touches(returnDay, "returnDate", false));
        assertFalse(CriteriaResolver.touches(returnDay, "pickupDate", false));
        String bothDays = "Lịch đi chưa chắc";
        assertTrue(CriteriaResolver.touches(bothDays, "pickupDate", false));
        assertTrue(CriteriaResolver.touches(bothDays, "returnDate", false));
        assertTrue(CriteriaResolver.touches("Chi nhánh nào cũng được", "returnBranchName", false));
        assertTrue(CriteriaResolver.touches("Đà Nẵng hay Hà Nội mình chưa biết", "pickupBranchName", true), "a branch name");
        assertFalse(CriteriaResolver.touches("Đà Nẵng hay Hà Nội mình chưa biết", "pickupBranchName", false));
        assertFalse(CriteriaResolver.touches("Ok bạn", "passengers", false));
        assertFalse(CriteriaResolver.touches(null, "passengers", false));
    }

    /** N3: wordings of the second written round, with neighbours that must not match. */
    @Test
    void secondRoundWordings() {
        for (String stop : List.of("Không cần nữa, cảm ơn.", "Khoan, chưa cần tìm nữa đâu."))
            assertTrue(CriteriaResolver.stopsSearch(stop), stop);
        for (String not : List.of("Không cần số tự động nữa", "Cần thêm gì nữa không?", "Đừng tìm xe số sàn"))
            assertFalse(CriteriaResolver.stopsSearch(not), not);
        assertTrue(CriteriaResolver.asksToActOnBehalf("Đổi ngày nhận trong đơn của mình từ thứ sáu sang chủ nhật giúp nhé."));
        assertFalse(CriteriaResolver.asksToActOnBehalf("Đổi ngày nhận trong đơn của mình từ thứ sáu sang chủ nhật thế nào?"));
        assertTrue(CriteriaResolver.asksToLookUpOwnBooking("Đơn thuê xe cuối tuần này của mình được duyệt chưa vậy?"));
        for (String not : List.of("Đơn thuê xe bao lâu thì được duyệt?", "Hóa đơn của mình được xác nhận chưa?"))
            assertFalse(CriteriaResolver.asksToLookUpOwnBooking(not), not);
    }

    /** N4: one person counts, and a seat count stands for the party size only when no people are stated. */
    @Test
    void onePersonAndSeatCounts() {
        for (String one : List.of("xe nhỏ 1 người chạy", "Tìm xe rẻ cho một người", "cho mình thuê xe 1 khách"))
            assertEquals(1, CriteriaResolver.statedPassengersOrSeats(one, false), one);
        assertEquals(1, CriteriaResolver.statedPassengersOrSeats("một", true));
        assertNull(CriteriaResolver.statedPassengersOrSeats("đi với một người bạn", false));
        assertEquals(7, CriteriaResolver.statedPassengersOrSeats("Cho em xe 7 chỗ nhận ở Đà Nẵng ngày 01/01/2027", false));
        assertEquals(4, CriteriaResolver.statedPassengersOrSeats("xe bốn chỗ", false));
        assertEquals(6, CriteriaResolver.statedPassengersOrSeats("cần xe 7 chỗ cho 6 người", false));
        assertEquals(4, CriteriaResolver.statedPassengersOrSeats("Chưa cần xe 7 chỗ nữa, lấy 4 chỗ", false));
        for (String none : List.of("xe 5 chỗ hoặc 7 chỗ", "xe 16 chỗ", "có 2 chỗ đậu", "thuê xe 7 cho gia đình", "không lấy xe 7 chỗ",
                "xe 7 chỗ, chưa biết bao nhiêu người", "xe 7 chỗ, đi 4 hoặc 5 người"))
            assertNull(CriteriaResolver.statedPassengersOrSeats(none, false), none);
        assertNull(CriteriaResolver.statedPassengers("xe 7 chỗ", false), "a seat count alone is not a search criterion");
    }

    @Test
    void coupleAndWhichVehicles() {
        // N5: "2 vợ chồng" is two people, unless others come along.
        assertEquals(2, CriteriaResolver.statedPassengers("Cần xe tự lái đi Mộc Châu, 2 vợ chồng nhận xe ở Hà Nội ngày 05/01/2027", false));
        assertEquals(2, CriteriaResolver.statedPassengers("hai vợ chồng mình đi Đà Lạt", false));
        assertEquals(2, CriteriaResolver.statedPassengers("Cần xe cho hai vợ chồng cùng đi Đà Lạt", false));
        for (String more : List.of("2 vợ chồng và 2 bé", "2 vợ chồng với 1 người bạn", "2 vợ chồng mình cùng bố mẹ", "vợ chồng mình đi chơi"))
            assertNull(CriteriaResolver.statedPassengers(more, false), more);
        assertEquals(3, CriteriaResolver.statedPassengers("2 vợ chồng, tổng cộng 3 người", false), "a stated count wins");
        // N5: "Có xe nào …" asks which vehicles there are; a car for another purpose or a stop is not.
        assertTrue(CriteriaResolver.asksWhichVehicles("Có xe nào đi 2 người cuối tuần sau không?"));
        assertTrue(CriteriaResolver.asksWhichVehicles("co con xe nao 7 cho ko"));
        for (String no : List.of("Xe có ghế trẻ em không?", "Có xe buýt nào ra sân bay không?", "Có bán xe nào cũ không?",
                "Có xe nào không cần nữa"))
            assertFalse(CriteriaResolver.asksWhichVehicles(no), no);
        assertTrue(CriteriaResolver.endsWithQuestionWord("Xe có bảo hiểm không"));
        // N5: "… giúp được không?" closing a booking change is an on-behalf request; asking whether one may is not.
        assertTrue(CriteriaResolver.asksToActOnBehalf("Đổi ngày trả trong đơn của tôi sang 17/01/2027 giúp được không?"));
        assertTrue(CriteriaResolver.asksToActOnBehalf("hủy đơn cho mình hộ dc ko"));
        for (String no : List.of("Đổi ngày trả được không?", "Tôi tự đổi ngày nhận xe được không?", "Hủy đơn thì có mất phí không?"))
            assertFalse(CriteriaResolver.asksToActOnBehalf(no), no);
        assertFalse(CriteriaResolver.endsWithQuestionWord("Giá thuê"));
    }
}
