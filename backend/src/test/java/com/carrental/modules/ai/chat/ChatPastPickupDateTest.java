package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.carrental.modules.ai.recommendation.RecommendationService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import com.carrental.security.Actor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * P4-M4.4 (website finding 20/11/2026): a pickup day that has already passed is refused in the turn it is given,
 * instead of after every other question. "Today" is the Vietnam calendar day.
 */
class ChatPastPickupDateTest {
    // 2026-11-19T18:30Z is already 20/11/2026 01:30 in Vietnam.
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-19T18:30:00Z"), ZoneOffset.UTC);
    final Actor renter = new Actor("u1", "USER", "Renter");
    final List<RentalBranchCatalog.Item> active = List.of(new RentalBranchCatalog.Item("dn", "KDrive Đà Nẵng"));
    RecommendationService recommendations;
    ChatVehicleSearch search;

    @BeforeEach
    void start() {
        var catalog = mock(RentalBranchCatalog.class);
        when(catalog.active()).thenReturn(active);
        recommendations = mock(RecommendationService.class);
        search = new ChatVehicleSearch(catalog, recommendations, CLOCK);
    }

    static ChatVehicleSearch.Session asked(String field) {
        return new ChatVehicleSearch.Session(null, null, null, null, null, null, null, field);
    }

    ChatVehicleSearch.Result answer(String message, ChatVehicleSearch.Session session) {
        var drafted = search.answerToAskedField(message, session, active);
        assertNotNull(drafted, "the backend reads the answer itself: " + message);
        return search.run(renter, message, drafted, session, active);
    }

    @Test
    void aPastPickupDayIsRefusedAtOnceAndAskedAgain() {
        var r = answer("11/10/2026", asked("pickupDate"));
        assertEquals("ASK_MISSING", r.intent());
        assertTrue(r.reply().startsWith("Ngày nhận 11/10/2026 đã qua; ngày nhận xe phải từ hôm nay (20/11/2026) trở đi. "), r.reply());
        assertTrue(r.reply().endsWith(ChatVehicleSearch.question(List.of("pickupDate", "returnDate", "pickupBranchId"), active)), r.reply());
        assertNull(r.criteria().pickupDate());
        assertEquals("pickupDate", r.criteria().askedField());
        assertEquals("pickupDate", r.missing().get(0));
        verifyNoInteractions(recommendations);
    }

    @Test
    void yesterdayInVietnamIsPastEvenWhenItIsStillThatDayInUtc() {
        var r = answer("19/11/2026", asked("pickupDate"));
        assertTrue(r.reply().startsWith("Ngày nhận 19/11/2026 đã qua"), r.reply());
        assertNull(r.criteria().pickupDate());
    }

    @Test
    void todayAndLaterAreAcceptedAndTheNextFieldIsAsked() {
        for (String day : List.of("20/11/2026", "25/12/2026")) {
            var r = answer(day, asked("pickupDate"));
            assertEquals("ASK_MISSING", r.intent());
            assertEquals(ChatVehicleSearch.question(List.of("returnDate", "pickupBranchId"), active), r.reply(), day);
            assertNotNull(r.criteria().pickupDate(), day);
            assertEquals("returnDate", r.criteria().askedField());
        }
    }

    @Test
    void aPastPickupCarriedFromAnEarlierTurnIsDroppedWithItsPastReturnDay() {
        // Both days given in one message: the pickup is past and so is the return day, so both are asked again.
        var r = answer("từ 11/10/2026 đến 15/10/2026", asked("pickupDate"));
        assertTrue(r.reply().startsWith("Ngày nhận 11/10/2026 đã qua"), r.reply());
        assertNull(r.criteria().pickupDate());
        assertNull(r.criteria().returnDate());
        // A future return day survives so the customer only corrects the pickup.
        var kept = answer("từ 11/10/2026 đến 28/11/2026", asked("pickupDate"));
        assertNull(kept.criteria().pickupDate());
        assertEquals("2026-11-28", kept.criteria().returnDate());
        verify(recommendations, never()).recommend(any(), any());
    }
}
