package com.carrental.modules.ai.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.List;

public record ItineraryPreviewRequest(
    @NotNull LocalDate tripDate,
    @NotBlank String startTime,
    @NotBlank String endTime,
    /** ITIN-Q-3B (17/12/2026): null or blank lets the backend pick the start (at most 3 tried, best plan kept). */
    String startLocationId,
    String preferredCategoryId,
    String startBranchId,
    boolean returnToBranch,
    /** ITIN-Q-2: optional 60-minute lunch break starting between 11:00 and 13:30; off by default, preview only. */
    boolean lunchBreak,
    /** ITIN-Q-3A (17/12/2026): at most 2 places the plan must hold, and at most 20 left out; none is the start. */
    List<String> mustVisitIds,
    List<String> excludedIds
) {
    public ItineraryPreviewRequest(LocalDate tripDate, String startTime, String endTime, String startLocationId,
            String preferredCategoryId, String startBranchId, boolean returnToBranch, boolean lunchBreak) {
        this(tripDate, startTime, endTime, startLocationId, preferredCategoryId, startBranchId, returnToBranch,
            lunchBreak, null, null);
    }

    public ItineraryPreviewRequest(LocalDate tripDate, String startTime, String endTime,
            String startLocationId, String preferredCategoryId) {
        this(tripDate, startTime, endTime, startLocationId, preferredCategoryId, null, false, false);
    }

    public ItineraryPreviewRequest(LocalDate tripDate, String startTime, String endTime, String startLocationId,
            String preferredCategoryId, String startBranchId, boolean returnToBranch) {
        this(tripDate, startTime, endTime, startLocationId, preferredCategoryId, startBranchId, returnToBranch, false);
    }

    public LocalTime parsedStartTime() {
        return parseTime(startTime, "Giờ bắt đầu");
    }

    public LocalTime parsedEndTime() {
        return parseTime(endTime, "Giờ kết thúc");
    }

    private static LocalTime parseTime(String val, String label) {
        if (val == null || !val.matches("^(?:[01][0-9]|2[0-3]):[0-5][0-9]$")) {
            throw com.carrental.exception.DomainException.bad(label + " phải có định dạng HH:mm.");
        }
        try {
            return LocalTime.parse(val);
        } catch (DateTimeParseException e) {
            throw com.carrental.exception.DomainException.bad(label + " không hợp lệ.");
        }
    }
}
