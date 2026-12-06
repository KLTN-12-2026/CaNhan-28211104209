package com.carrental.modules.ai.chat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** Process-wide for the singleton chat adapter; attempts are never refunded after dispatch. */
final class GeminiDailyLimit {
    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");
    private final Clock clock;
    private final int limit;
    private LocalDate day;
    private int used;

    GeminiDailyLimit(Clock clock, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Giới hạn Gemini phải lớn hơn 0.");
        this.clock = clock;
        this.limit = limit;
    }

    synchronized boolean acquire() {
        LocalDate today = LocalDate.now(clock.withZone(PACIFIC));
        if (!today.equals(day)) { day = today; used = 0; }
        if (used >= limit) return false;
        used++;
        return true;
    }

    int limit() { return limit; }
}
