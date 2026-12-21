package com.carrental.modules.booking.service;

import com.carrental.modules.booking.entity.Booking;
import com.carrental.modules.booking.repository.BookingRepository;
import com.carrental.security.OpenBookingGuard;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Component;

/** One definition of "unfinished": confirmed, on the road, returned but not completed, or a pending hold that has not expired. */
@Component
public class UnfinishedBookings implements OpenBookingGuard {
    private final BookingRepository repo;
    private final Clock clock;
    public UnfinishedBookings(BookingRepository repo, Clock clock) { this.repo = repo; this.clock = clock; }

    static boolean unfinished(Booking booking, Instant now) {
        return Set.of("CONFIRMED", "IN_PROGRESS", "RETURNED").contains(booking.status)
            || ("PENDING".equals(booking.status) && booking.expiresAt != null && booking.expiresAt.isAfter(now));
    }

    @Override public boolean hasUnfinishedBooking(String userId) {
        Instant now = clock.instant();
        return repo.findByUserIdOrderByCreatedAtDescIdAsc(userId).stream().anyMatch(booking -> unfinished(booking, now));
    }
}
