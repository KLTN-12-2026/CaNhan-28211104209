package com.carrental;

import com.carrental.exception.DomainException;
import com.carrental.modules.booking.service.SchedulePolicy;
import com.carrental.modules.booking.service.SchedulePolicy.Slot;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class HoldNoticeTest {
    private static final Instant NOW = Instant.parse("2026-12-12T03:00:00Z");
    private static final String GENERIC = "Xe đã có đơn trùng khoảng thuê.";
    private static final String HOLD = "Xe đang được giữ tạm cho một yêu cầu khác trong thời gian này. Lượt giữ có thể hết hạn trong tối đa 2 giờ; bạn có thể thử lại sau hoặc chọn xe khác.";

    private Slot slot(String status, String user, long start, Instant expires) {
        return new Slot(null, "dn", "dn", NOW.plusSeconds(start), NOW.plusSeconds(172800),
            status, expires, true, user);
    }

    private void conflict(Slot blocker, Slot added, String expected) {
        var error = assertThrows(DomainException.class,
            () -> SchedulePolicy.validate("dn", List.of(blocker, added), NOW, added));
        assertEquals(409, error.status.value());
        assertEquals(expected, error.getMessage());
    }

    @Test void otherCustomersLiveHoldUsesNoticeRegardlessOfSortOrder() {
        for (long start : new long[]{3600, 7200, 10800}) {
            conflict(slot("PENDING", "owner", start, NOW.plusSeconds(7200)),
                slot("PENDING", "customer", 7200, NOW.plusSeconds(7200)), HOLD);
        }
    }

    @Test void ownHoldAndUnknownOwnersKeepGenericMessage() {
        var added = slot("PENDING", "customer", 7200, NOW.plusSeconds(7200));
        conflict(slot("PENDING", "customer", 3600, NOW.plusSeconds(7200)), added, GENERIC);
        conflict(slot("PENDING", null, 3600, NOW.plusSeconds(7200)), added, GENERIC);
        conflict(slot("PENDING", "owner", 3600, NOW.plusSeconds(7200)),
            slot("PENDING", null, 7200, NOW.plusSeconds(7200)), GENERIC);
    }

    @Test void committedAndRetainedCalendarBookingsKeepGenericMessage() {
        for (String status : List.of("CONFIRMED", "IN_PROGRESS", "RETURNED", "COMPLETED")) {
            conflict(slot(status, "owner", 3600, null),
                slot("PENDING", "customer", 7200, NOW.plusSeconds(7200)), GENERIC);
        }
    }

    @Test void expiredHoldIncludingExactExpiryDoesNotBlock() {
        var added = slot("PENDING", "customer", 7200, NOW.plusSeconds(7200));
        for (Instant expires : List.of(NOW.minusSeconds(1), NOW)) {
            assertDoesNotThrow(() -> SchedulePolicy.validate("dn",
                List.of(slot("PENDING", "owner", 3600, expires), added), NOW, added));
        }
    }

    @Test void staffAndSearchLegacyValidationKeepGenericMessage() {
        var rows = List.of(slot("PENDING", "owner", 3600, NOW.plusSeconds(7200)),
            slot("PENDING", "customer", 7200, NOW.plusSeconds(7200)));
        var legacy = assertThrows(DomainException.class, () -> SchedulePolicy.validate("dn", rows, NOW));
        var staff = assertThrows(DomainException.class, () -> SchedulePolicy.validate("dn", rows, NOW, null));
        assertEquals(GENERIC, legacy.getMessage());
        assertEquals(GENERIC, staff.getMessage());
    }

    @Test void unrelatedExistingOverlapDoesNotBecomeHoldNotice() {
        var added = slot("PENDING", "customer", 10800, NOW.plusSeconds(7200));
        var error = assertThrows(DomainException.class, () -> SchedulePolicy.validate("dn",
            List.of(slot("PENDING", "owner", 3600, NOW.plusSeconds(7200)),
                slot("CONFIRMED", "someone", 7200, null), added), NOW, added));
        assertEquals(GENERIC, error.getMessage());
    }

    @Test void holdAlongsideConfirmedBookingKeepsGenericMessage() {
        var added = slot("PENDING", "customer", 7200, NOW.plusSeconds(7200));
        conflict3(slot("PENDING", "owner", 3600, NOW.plusSeconds(7200)), slot("CONFIRMED", "someone", 10800, null), added);
        conflict3(slot("CONFIRMED", "someone", 3600, null), slot("PENDING", "owner", 10800, NOW.plusSeconds(7200)), added);
    }

    private void conflict3(Slot a, Slot b, Slot added) {
        var error = assertThrows(DomainException.class,
            () -> SchedulePolicy.validate("dn", List.of(a, b, added), NOW, added));
        assertEquals(GENERIC, error.getMessage());
    }
}
