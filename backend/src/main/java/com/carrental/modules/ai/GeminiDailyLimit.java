package com.carrental.modules.ai;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * G1 (RT-GEM-CHAT): one process-wide budget for every Gemini call (chat now; criteria parser and itinerary
 * explanation reuse it), kept under the free tier of gemini-3.5-flash-lite (15 requests/minute, 500/day,
 * day reset at 00:00 Pacific). Attempts are never refunded after dispatch.
 */
@Component
public final class GeminiDailyLimit {
    public enum Refusal { NONE, DAILY, MINUTE }

    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");
    /** Default per-minute cap, below Google's 15 requests per minute for the free tier. */
    public static final int DEFAULT_PER_MINUTE = 12;
    private final Clock clock;
    private final int limit;
    private final int perMinute;
    private final ArrayDeque<Instant> lastMinute = new ArrayDeque<>();
    private LocalDate day;
    private int used;

    @Autowired
    public GeminiDailyLimit(@Value("${app.gemini-daily-limit:450}") int limit,
                            @Value("${app.gemini-per-minute-limit:" + DEFAULT_PER_MINUTE + "}") int perMinute) {
        this(Clock.systemUTC(), limit, perMinute);
    }

    public GeminiDailyLimit(Clock clock, int limit) { this(clock, limit, DEFAULT_PER_MINUTE); }

    public GeminiDailyLimit(Clock clock, int limit, int perMinute) {
        if (limit < 1) throw new IllegalArgumentException("Giới hạn Gemini phải lớn hơn 0.");
        if (perMinute < 1) throw new IllegalArgumentException("Giới hạn Gemini mỗi phút phải lớn hơn 0.");
        this.clock = clock;
        this.limit = limit;
        this.perMinute = perMinute;
    }

    /** Takes one request from both the daily and the per-minute budget, or neither. */
    public synchronized Refusal tryAcquire() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, PACIFIC);
        if (!today.equals(day)) { day = today; used = 0; }
        if (used >= limit) return Refusal.DAILY;
        while (!lastMinute.isEmpty() && !lastMinute.peekFirst().isAfter(now.minusSeconds(60))) lastMinute.pollFirst();
        if (lastMinute.size() >= perMinute) return Refusal.MINUTE;
        used++;
        lastMinute.addLast(now);
        return Refusal.NONE;
    }

    public int limit() { return limit; }

    public int perMinute() { return perMinute; }
}
