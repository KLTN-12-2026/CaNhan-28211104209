package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatRouteGuideTest {
    @Test void unrelatedQuestionsKeepTheirExistingPath() {
        for (String q : List.of("giao xe còn bao nhiêu xăng", "xe có đầy bình không",
                "nhận ở Đà Nẵng trả ở Huế được không", "tìm xe đi Huế 7 chỗ", "Huế có gì chơi",
                "Trên đường xe có đầy bình không?", "Trạm xăng", "Tôi muốn sạc điện thoại",
                "Từ sáng đến tối xe có đầy bình không?", "Từ Đà Nẵng đến Huế có địa điểm trả xe nào?",
                "Đi du lịch từ Đà Nẵng đến Huế có cần giấy tờ gì?", "Gợi ý điểm chụp ảnh ở Đà Nẵng từ sáng đến tối",
                "điểm tham quan ở Huế từ 8 giờ đến 17 giờ",
                "Gợi ý điểm chụp ảnh ở Đà Nẵng từ buổi sáng đến buổi tối", "điểm du lịch ở Huế từ hôm nay đến năm sau"))
            assertNull(ChatRouteGuide.entry(q), q);
    }

    @Test void datesAndRentalRequestsStayWithVehicleSearch() {
        for (String q : List.of("Tôi muốn thuê xe đi chơi từ 10 đến 14/01/2027", "thuê xe đi chơi từ ngày 10 tới ngày 12",
                "Tìm xe 7 chỗ đi tham quan từ Đà Nẵng đến Huế", "đặt xe đi chơi từ 2 đến 4 người",
                "từ 10 đến 14/01 đi chơi Hội An"))
            assertNull(ChatRouteGuide.entry(q), q);
    }

    @Test void routeQuestionsPickTheGuideEntry() {
        assertEquals(ChatRouteGuide.PLACES, ChatRouteGuide.entry(
            "từ Kdrive Đà Nẵng đến Kdrive Huế có địa điểm tham quan nổi bật nào mà tôi có thể ghé thăm không"));
        assertEquals(ChatRouteGuide.PLACES, ChatRouteGuide.entry("tu da nang ra hue doc duong co cho nao ghe choi"));
        // C-ITIN-CHAT2: photo spots or sightseeing along a route stay with the route guide, not a one-area plan.
        for (String q : List.of("Từ Huế đến Đà Nẵng có điểm chụp ảnh nào?", "từ Đà Nẵng ra Huế có điểm du lịch nào trên đường"))
            assertEquals(ChatRouteGuide.PLACES, ChatRouteGuide.entry(q), q);
        assertEquals(ChatRouteGuide.FUEL, ChatRouteGuide.entry(
            "trên tuyến đường di chuyển giữa 2 Kdrive có bao nhiêu trạm đổ xăng"));
        assertEquals(ChatRouteGuide.FUEL, ChatRouteGuide.entry("thuê xe từ Đà Nẵng ra Huế trên đường có cây xăng không"));
    }
}
