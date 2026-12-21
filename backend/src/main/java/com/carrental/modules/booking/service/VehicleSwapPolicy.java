package com.carrental.modules.booking.service;

import com.carrental.modules.booking.entity.Booking;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** NV5c: the stored proposal to move a confirmed booking to another car (plain JSON maps, instants as ISO text). */
public final class VehicleSwapPolicy {
    public static final String PROPOSED = "PROPOSED", ACCEPTED = "ACCEPTED", DECLINED = "DECLINED", SUPERSEDED = "SUPERSEDED", EXPIRED = "EXPIRED";
    /** A proposal waits for the customer at most this long, and never past the end of the pickup window. */
    public static final Duration ANSWER_WINDOW = Duration.ofHours(24);
    public static final String PRICE_NOTE = "Giá thuê, tiền cọc và tổng tiền giữ nguyên như đơn đã xác nhận; khách không trả thêm khi xe thay thế có giá niêm yết cao hơn.";
    private static final ObjectMapper JSON = new ObjectMapper();

    private VehicleSwapPolicy() {}

    /** Last moment the car can still be handed over: end of the pickup day (Vietnam) for day-based bookings, the pickup time for older ones. */
    public static Instant cutoff(Booking b) {
        if (RentalTerms.CALENDAR_POLICY.equals(b.policyVersion))
            return b.startAt.atZone(RentalTerms.VIETNAM).toLocalDate().plusDays(1).atStartOfDay(RentalTerms.VIETNAM).toInstant();
        return b.startAt;
    }

    public static Map<String, Object> read(String json) {
        if (json == null || json.isBlank()) return null;
        try { return JSON.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {}); }
        catch (java.io.IOException e) { throw new IllegalStateException(e); }
    }

    public static String write(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }

    public static boolean expired(Map<String, Object> p, Instant now) {
        return PROPOSED.equals(p.get("status")) && !Instant.parse((String) p.get("expiresAt")).isAfter(now);
    }

    /** What the booking page shows: the latest proposal, a lapsed one reported as EXPIRED. */
    public static Map<String, Object> view(String json, Instant now) {
        var p = read(json);
        if (p != null && expired(p, now)) p.put("status", EXPIRED);
        return p;
    }

    public static String append(String history, Map<String, Object> entry) {
        List<Object> list = new ArrayList<>();
        if (history != null && !history.isBlank()) {
            try { list = JSON.readValue(history, new TypeReference<ArrayList<Object>>() {}); }
            catch (java.io.IOException e) { throw new IllegalStateException(e); }
        }
        list.add(entry);
        return write(list);
    }
}
