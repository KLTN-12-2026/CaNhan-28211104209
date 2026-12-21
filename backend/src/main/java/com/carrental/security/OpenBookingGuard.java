package com.carrental.security;

/**
 * NV2 (20/12/2026): the name on the profile is what staff match against the licence, so it stays fixed while a booking
 * is unfinished. The booking module implements this contract, so user does not depend on booking.
 */
public interface OpenBookingGuard {
    boolean hasUnfinishedBooking(String userId);
}
