package com.carrental.modules.ai.itinerary.dto;

import java.util.List;

public record ItineraryPreviewResponse(
    Status status,
    CriteriaInfo criteria,
    List<String> orderedLocationIds,
    List<ScheduleItem> items,
    Totals totals,
    String fingerprint,
    List<String> notices,
    String planSource,
    CandidateSet candidateSet,
    Explanation explanation,
    List<Suggestion> suggestions,
    BranchJourney branchJourney,
    LunchBreak lunchBreak
) {
    public ItineraryPreviewResponse {
        suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
    }

    public ItineraryPreviewResponse(Status status, CriteriaInfo criteria, List<String> orderedLocationIds,
            List<ScheduleItem> items, Totals totals, String fingerprint, List<String> notices, String planSource,
            CandidateSet candidateSet, Explanation explanation, List<Suggestion> suggestions) {
        this(status, criteria, orderedLocationIds, items, totals, fingerprint, notices, planSource, candidateSet,
            explanation, suggestions, null, null);
    }

    public ItineraryPreviewResponse(Status status, CriteriaInfo criteria, List<String> orderedLocationIds,
            List<ScheduleItem> items, Totals totals, String fingerprint, List<String> notices, String planSource,
            CandidateSet candidateSet, Explanation explanation, List<Suggestion> suggestions, BranchJourney branchJourney) {
        this(status, criteria, orderedLocationIds, items, totals, fingerprint, notices, planSource, candidateSet,
            explanation, suggestions, branchJourney, null);
    }

    /**
     * ITIN-Q-2: the lunch break of a plan that asked for one. afterStops: stops visited before it (0 = before the first
     * visit); idleMinutes: time spent waiting for 11:00 before it starts. The break is not counted as waiting.
     */
    public record LunchBreak(int afterStops, String start, String end, int minutes, int idleMinutes) {}
    public ItineraryPreviewResponse withLunchBreak(LunchBreak lunch) {
        return new ItineraryPreviewResponse(status, criteria, orderedLocationIds, items, totals, fingerprint, notices,
            planSource, candidateSet, explanation, suggestions, branchJourney, lunch);
    }

    /** Existing totals remain stop-to-stop; journey totals include the optional branch legs. */
    public record BranchLeg(String branchId, String branchName, int travelMinutes, double distanceKm) {}
    public record BranchJourney(BranchLeg outbound, BranchLeg inbound, int totalTravelMinutes,
                                double totalDistanceKm, String finishTime) {}
    public ItineraryPreviewResponse withBranchJourney(BranchJourney journey) {
        return new ItineraryPreviewResponse(status, criteria, orderedLocationIds, items, totals, fingerprint, notices,
            planSource, candidateSet, explanation, suggestions, journey, lunchBreak);
    }

    /** Response with plan context and explanation, without suggestions. */
    public ItineraryPreviewResponse(Status status, CriteriaInfo criteria, List<String> orderedLocationIds,
            List<ScheduleItem> items, Totals totals, String fingerprint, List<String> notices, String planSource,
            CandidateSet candidateSet, Explanation explanation) {
        this(status, criteria, orderedLocationIds, items, totals, fingerprint, notices, planSource, candidateSet,
            explanation, List.of());
    }

    /** Response without plan context: no plan attempted yet. */
    public ItineraryPreviewResponse(Status status, CriteriaInfo criteria, List<String> orderedLocationIds,
            List<ScheduleItem> items, Totals totals, String fingerprint, List<String> notices) {
        this(status, criteria, orderedLocationIds, items, totals, fingerprint, notices, null, null, null);
    }

    /** Response with plan context and no explanation yet. */
    public ItineraryPreviewResponse(Status status, CriteriaInfo criteria, List<String> orderedLocationIds,
            List<ScheduleItem> items, Totals totals, String fingerprint, List<String> notices, String planSource,
            CandidateSet candidateSet) {
        this(status, criteria, orderedLocationIds, items, totals, fingerprint, notices, planSource, candidateSet, null);
    }

    public ItineraryPreviewResponse withPlanContext(String planSource, CandidateSet candidateSet) {
        return new ItineraryPreviewResponse(status, criteria, orderedLocationIds, items, totals, fingerprint, notices,
            planSource, candidateSet, explanation, suggestions, branchJourney, lunchBreak);
    }

    /** ITIN-Q-3B: the same response with other criteria and notices (automatic start). */
    public ItineraryPreviewResponse withCriteriaAndNotices(CriteriaInfo criteria, List<String> notices) {
        return new ItineraryPreviewResponse(status, criteria, orderedLocationIds, items, totals, fingerprint, notices,
            planSource, candidateSet, explanation, suggestions, branchJourney, lunchBreak);
    }

    /** G4: the explanation never changes the schedule, its order or the fingerprint. */
    public ItineraryPreviewResponse withExplanation(Explanation explanation) {
        return new ItineraryPreviewResponse(status, criteria, orderedLocationIds, items, totals, fingerprint, notices,
            planSource, candidateSet, explanation, suggestions, branchJourney, lunchBreak);
    }

    /** RT-ITIN-NOPLAN: suggestions never change the plan, its order, notices or fingerprint. */
    public ItineraryPreviewResponse withSuggestions(List<Suggestion> suggestions) {
        return new ItineraryPreviewResponse(status, criteria, orderedLocationIds, items, totals, fingerprint, notices,
            planSource, candidateSet, explanation, suggestions, branchJourney, lunchBreak);
    }

    /**
     * RT-ITIN-NOPLAN: a changed time window or start location for which the same backend search, run during this
     * preview, found a VALIDATED plan. Only offered with NO_FEASIBLE_PLAN; never applied by the backend.
     * kind: LATER_END, EARLIER_START or OTHER_START; locationCount is the size of the plan that was found.
     */
    public record Suggestion(String kind, String startTime, String endTime, String startLocationId,
                             String startLocationName, int locationCount) {}
    public static final String SUGGEST_LATER_END = "LATER_END";
    public static final String SUGGEST_EARLIER_START = "EARLIER_START";
    public static final String SUGGEST_OTHER_START = "OTHER_START";

    /** BACKEND_SEARCH: the backend examined every 2..4 stop order of the candidate set (G3: always the source of a plan). */
    public static final String PLAN_SOURCE_BACKEND_SEARCH = "BACKEND_SEARCH";

    /** Finite set used for planning; excluded locations carry the missing or closed fact. */
    public record CandidateSet(int eligibleCount, List<String> candidateIds, List<ExcludedLocation> excluded,
                               List<String> truncatedLocationIds) {}
    public record ExcludedLocation(String locationId, String reason) {}

    /**
     * G4 (RT-ITIN-P2-EXPLAIN): wording for a VALIDATED plan only. source GEMINI (checked against the plan's own
     * numbers) or TEMPLATE (written by the backend; fallbackReason says why Gemini was not used). Never saved.
     */
    public record Explanation(String source, String summary, List<StopNote> stops, String fallbackReason) {}
    public record StopNote(String locationId, String note) {}
    public static final String EXPLANATION_GEMINI = "GEMINI";
    public static final String EXPLANATION_TEMPLATE = "TEMPLATE";

    public enum Status {
        VALIDATED,
        NEEDS_DATA,
        NO_FEASIBLE_PLAN,
        UNAVAILABLE
    }

    public record CriteriaInfo(
        String contractVersion,
        int planVersion,
        String tripDate,
        String startTime,
        String endTime,
        String startLocationId,
        String startLocationName,
        String preferredCategoryId,
        String fingerprint,
        /** ITIN-Q-3A: the customer's must-visit and left-out places, sorted; absent when none. */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        List<String> mustVisitIds,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        List<String> excludedIds,
        /**
         * ITIN-Q-3B: the starts the backend tried, in the order tried, when the customer left the start empty; absent
         * otherwise. Preview only: a saved itinerary keeps the chosen start as a normal start.
         */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
        List<String> autoStartTriedIds
    ) {
        public CriteriaInfo(String contractVersion, int planVersion, String tripDate, String startTime, String endTime,
                String startLocationId, String startLocationName, String preferredCategoryId, String fingerprint) {
            this(contractVersion, planVersion, tripDate, startTime, endTime, startLocationId, startLocationName,
                preferredCategoryId, fingerprint, null, null, null);
        }

        public CriteriaInfo(String contractVersion, int planVersion, String tripDate, String startTime, String endTime,
                String startLocationId, String startLocationName, String preferredCategoryId, String fingerprint,
                List<String> mustVisitIds, List<String> excludedIds) {
            this(contractVersion, planVersion, tripDate, startTime, endTime, startLocationId, startLocationName,
                preferredCategoryId, fingerprint, mustVisitIds, excludedIds, null);
        }

        /** ITIN-Q-3B: the same criteria marked as having an automatically chosen start. */
        public CriteriaInfo withAutoStart(List<String> triedIds) {
            return new CriteriaInfo(contractVersion, planVersion, tripDate, startTime, endTime, startLocationId,
                startLocationName, preferredCategoryId, fingerprint, mustVisitIds, excludedIds,
                triedIds == null || triedIds.isEmpty() ? null : List.copyOf(triedIds));
        }

        /** The same criteria with these constraints; empty lists are kept as absent. */
        public CriteriaInfo withConstraints(List<String> must, List<String> excluded) {
            return new CriteriaInfo(contractVersion, planVersion, tripDate, startTime, endTime, startLocationId,
                startLocationName, preferredCategoryId, fingerprint,
                must == null || must.isEmpty() ? null : List.copyOf(must),
                excluded == null || excluded.isEmpty() ? null : List.copyOf(excluded), autoStartTriedIds);
        }

        public CriteriaInfo(
            String contractVersion,
            int planVersion,
            String tripDate,
            String startTime,
            String endTime,
            String startLocationId,
            String startLocationName,
            String preferredCategoryId
        ) {
            this(contractVersion, planVersion, tripDate, startTime, endTime, startLocationId, startLocationName, preferredCategoryId, null);
        }
    }

    public record ScheduleItem(
        int sortOrder,
        String locationId,
        String locationName,
        String categoryName,
        double latitude,
        double longitude,
        String arrival,
        String departure,
        Integer dwellMinutes,
        Integer waitMinutes,
        Integer travelToNextMinutes,
        Double distanceToNextMeters,
        String hoursState,
        String fullHoursDescription,
        String hoursEvidenceUrl,
        String hoursVerifiedAt,
        String durationEvidenceUrl,
        String durationVerifiedAt,
        String osmAttribution,
        String contractVersion,
        com.carrental.modules.location.service.VisitMetadata visitMetadata
    ) {
        public ScheduleItem(
            int sortOrder,
            String locationId,
            String locationName,
            String categoryName,
            double latitude,
            double longitude,
            String arrival,
            String departure,
            Integer dwellMinutes,
            Integer waitMinutes,
            Integer travelToNextMinutes,
            Double distanceToNextMeters,
            String hoursState,
            String fullHoursDescription,
            String hoursEvidenceUrl,
            String hoursVerifiedAt,
            String durationEvidenceUrl,
            String durationVerifiedAt,
            String osmAttribution,
            String contractVersion
        ) {
            this(sortOrder, locationId, locationName, categoryName, latitude, longitude, arrival, departure,
                 dwellMinutes, waitMinutes, travelToNextMinutes, distanceToNextMeters, hoursState,
                 fullHoursDescription, hoursEvidenceUrl, hoursVerifiedAt, durationEvidenceUrl, durationVerifiedAt,
                 osmAttribution, contractVersion, null);
        }
    }

    public record Totals(
        int totalDwellMinutes,
        int totalWaitMinutes,
        int totalTravelMinutes,
        double totalDistanceMeters,
        int locationCount
    ) {}
}
