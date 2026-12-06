package com.carrental.modules.ai;

import static org.junit.jupiter.api.Assertions.*;

import java.time.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** G1 (RT-GEM-CHAT): the one Gemini budget shared by every Gemini call, under the flash-lite free tier. */
class GeminiDailyLimitTest {
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-03T12:00:00Z"));
    final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now.get(), zone); }
        public Instant instant() { return now.get(); }
    };

    @Test void productionDefaultsStayUnderTheFreeTier() {
        var limit = new GeminiDailyLimit(450, GeminiDailyLimit.DEFAULT_PER_MINUTE);
        assertEquals(450, limit.limit());
        assertEquals(12, limit.perMinute());
        assertTrue(limit.limit() < 500 && limit.perMinute() < 15, "below Google's 500/day and 15/minute");
    }

    @Test void dailyBudgetIsSharedAndRefusalsDoNotCount() {
        var limit = new GeminiDailyLimit(clock, 3, 100);
        for (int i = 0; i < 3; i++) assertEquals(GeminiDailyLimit.Refusal.NONE, limit.tryAcquire());
        assertEquals(GeminiDailyLimit.Refusal.DAILY, limit.tryAcquire());
        assertEquals(GeminiDailyLimit.Refusal.DAILY, limit.tryAcquire());
        // 2026-12-04T08:00Z is 00:00 in Los Angeles: a new Pacific day, not a new UTC day.
        now.set(Instant.parse("2026-12-04T07:59:59Z"));
        assertEquals(GeminiDailyLimit.Refusal.DAILY, limit.tryAcquire());
        now.set(Instant.parse("2026-12-04T08:00:00Z"));
        assertEquals(GeminiDailyLimit.Refusal.NONE, limit.tryAcquire());
    }

    @Test void perMinuteWindowSlidesAndAMinuteRefusalDoesNotSpendTheDay() {
        var limit = new GeminiDailyLimit(clock, 3, 2);
        assertEquals(GeminiDailyLimit.Refusal.NONE, limit.tryAcquire());
        now.set(now.get().plusSeconds(20));
        assertEquals(GeminiDailyLimit.Refusal.NONE, limit.tryAcquire());
        now.set(now.get().plusSeconds(39));
        assertEquals(GeminiDailyLimit.Refusal.MINUTE, limit.tryAcquire(), "two calls in the last 59 s");
        assertEquals(GeminiDailyLimit.Refusal.MINUTE, limit.tryAcquire());
        now.set(now.get().plusSeconds(1));
        assertEquals(GeminiDailyLimit.Refusal.NONE, limit.tryAcquire(), "the first call is 60 s old");
        now.set(now.get().plusSeconds(120));
        assertEquals(GeminiDailyLimit.Refusal.DAILY, limit.tryAcquire(), "minute refusals never used the daily budget");
    }

    @Test void nonPositiveLimitsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new GeminiDailyLimit(clock, 0, 12));
        assertThrows(IllegalArgumentException.class, () -> new GeminiDailyLimit(clock, 450, 0));
    }
}
