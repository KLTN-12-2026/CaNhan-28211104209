package com.carrental.modules.ai.itinerary.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

public record CreateItineraryRequest(
    @NotBlank @Size(min = 1, max = 200) String title,
    @NotBlank String fingerprint,
    @NotNull LocalDate tripDate,
    @NotBlank String startTime,
    @NotBlank String endTime,
    @NotBlank String startLocationId,
    String preferredCategoryId,
    @NotEmpty @Size(min = 2, max = 4) List<String> orderedLocationIds,
    String startBranchId,
    boolean returnToBranch,
    /** ITIN-Q-2: only so a lunch preview is refused with a clear message; such plans are not saved. */
    boolean lunchBreak,
    /** ITIN-Q-3A: the preview's must-visit and left-out places; save checks the order against them again. */
    List<String> mustVisitIds,
    List<String> excludedIds
) {
    public CreateItineraryRequest(String title, String fingerprint, LocalDate tripDate, String startTime,
            String endTime, String startLocationId, String preferredCategoryId, List<String> orderedLocationIds,
            String startBranchId, boolean returnToBranch, boolean lunchBreak) {
        this(title, fingerprint, tripDate, startTime, endTime, startLocationId, preferredCategoryId,
            orderedLocationIds, startBranchId, returnToBranch, lunchBreak, null, null);
    }

    public CreateItineraryRequest(String title, String fingerprint, LocalDate tripDate, String startTime,
            String endTime, String startLocationId, String preferredCategoryId, List<String> orderedLocationIds,
            String startBranchId, boolean returnToBranch) {
        this(title, fingerprint, tripDate, startTime, endTime, startLocationId, preferredCategoryId,
            orderedLocationIds, startBranchId, returnToBranch, false);
    }

    public CreateItineraryRequest(String title, String fingerprint, LocalDate tripDate, String startTime,
            String endTime, String startLocationId, String preferredCategoryId, List<String> orderedLocationIds) {
        this(title, fingerprint, tripDate, startTime, endTime, startLocationId, preferredCategoryId,
            orderedLocationIds, null, false, false);
    }
}
