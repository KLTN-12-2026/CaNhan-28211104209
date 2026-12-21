package com.carrental.modules.ai.itinerary.service;

import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;

/** Test-only bridge to the explainer's package-private plan facts and template, for tests in other packages. */
public final class GeminiItineraryExplainerTestAccess {
    private GeminiItineraryExplainerTestAccess() {}

    /** The facts sent to Gemini plus the times an explanation may mention. */
    public static String plan(ItineraryPreviewResponse response) {
        var plan = GeminiItineraryExplainer.Plan.of(response);
        return plan.facts() + " times=" + plan.times();
    }

    /** Whether a summary (with empty stop notes) passes the explainer's fact check for this plan. */
    public static boolean faithful(ItineraryPreviewResponse response, String summary) {
        var plan = GeminiItineraryExplainer.Plan.of(response);
        var notes = plan.stops().stream().map(s -> new ItineraryPreviewResponse.StopNote(s.locationId(), "")).toList();
        return GeminiItineraryExplainer.faithful(plan,
            new ItineraryPreviewResponse.Explanation(ItineraryPreviewResponse.EXPLANATION_GEMINI, summary, notes, null));
    }

    public static String templateSummary(ItineraryPreviewResponse response) {
        var plan = GeminiItineraryExplainer.Plan.of(response);
        return GeminiItineraryExplainer.template(plan, GeminiItineraryExplainer.Fallback.DISABLED).summary();
    }
}
