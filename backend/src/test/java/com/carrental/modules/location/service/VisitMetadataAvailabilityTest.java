package com.carrental.modules.location.service;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.location.service.VisitMetadata.Availability;
import com.carrental.modules.location.service.VisitMetadata.Hours;
import com.carrental.modules.location.service.VisitMetadata.Interval;
import com.carrental.modules.location.service.VisitMetadata.State;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** RT-TRIPMAP: open-on-arrival status used by the trip route suggestions. */
class VisitMetadataAvailabilityTest {
    // 2026-12-19 is a Saturday, 2026-12-20 a Sunday, 2026-12-21 a Monday.
    private static final LocalDate SAT = LocalDate.of(2026, 12, 19), SUN = SAT.plusDays(1), MON = SAT.plusDays(2);

    private static Hours open(String start, String end, boolean nextDay) { return new Hours(State.INTERVALS, List.of(new Interval(start, end, nextDay))); }

    private static VisitMetadata metadata(Map<DayOfWeek, Hours> weekly, Map<LocalDate, Hours> exceptions) {
        return new VisitMetadata("Asia/Ho_Chi_Minh", weekly, exceptions, 60, null, null);
    }

    private static Availability at(VisitMetadata m, LocalDate date, String time) { return m.availabilityAt(date, LocalTime.parse(time)).availability(); }

    @Test
    void insideBeforeAndAfterTheOpeningHours() {
        var m = metadata(Map.of(DayOfWeek.SATURDAY, new Hours(State.INTERVALS,
            List.of(new Interval("07:00", "11:30", false), new Interval("13:30", "17:00", false)))), Map.of());
        assertEquals(Availability.OPEN, at(m, SAT, "07:00"), "the opening minute is open");
        assertEquals(Availability.OPEN, at(m, SAT, "11:29"));
        var lunch = m.availabilityAt(SAT, LocalTime.of(12, 0));
        assertEquals(Availability.OPENS_LATER, lunch.availability());
        assertEquals("13:30", lunch.opensAt(), "the next opening of that day is given");
        assertEquals("07:00", m.availabilityAt(SAT, LocalTime.of(6, 0)).opensAt());
        assertEquals(Availability.CLOSED, at(m, SAT, "17:00"), "the closing minute is closed");
        assertNull(m.availabilityAt(SAT, LocalTime.of(18, 0)).opensAt());
    }

    @Test
    void closedUnknownAndAllDayStates() {
        var m = metadata(Map.of(DayOfWeek.SATURDAY, new Hours(State.CLOSED, List.of()), DayOfWeek.MONDAY, new Hours(State.OPEN_24H, List.of())), Map.of());
        assertEquals(Availability.CLOSED, at(m, SAT, "10:00"));
        assertEquals(Availability.UNKNOWN, at(m, SUN, "10:00"), "a day without facts is never treated as open");
        assertEquals(Availability.OPEN, at(m, MON, "03:00"));
    }

    @Test
    void anIntervalOfThePreviousDayThatRunsPastMidnightCounts() {
        var m = metadata(Map.of(DayOfWeek.SATURDAY, open("18:00", "02:00", true), DayOfWeek.SUNDAY, new Hours(State.CLOSED, List.of())), Map.of());
        assertEquals(Availability.OPEN, at(m, SAT, "23:30"), "open late on the starting day");
        assertEquals(Availability.OPEN, at(m, SUN, "01:00"), "Saturday's night still covers early Sunday even though Sunday is CLOSED");
        assertEquals(Availability.CLOSED, at(m, SUN, "02:00"));
    }

    @Test
    void anExceptionDateReplacesTheWeeklyHours() {
        var m = metadata(Map.of(DayOfWeek.SATURDAY, open("08:00", "17:00", false)), Map.of(SAT, new Hours(State.CLOSED, List.of())));
        assertEquals(Availability.CLOSED, at(m, SAT, "10:00"));
        assertEquals(Availability.OPEN, at(m, SAT.plusWeeks(1), "10:00"), "only that date changes");
    }
}
