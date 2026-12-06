package com.carrental.security;

/** Operation owns compensation data; booking calls this contract without depending on operation. */
public interface CompensationGuard {
    void requireNoOverdueDebt(Actor actor);
    void requireSettledBooking(String bookingId);
}
