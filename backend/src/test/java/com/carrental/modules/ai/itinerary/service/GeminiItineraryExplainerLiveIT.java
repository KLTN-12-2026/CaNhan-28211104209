package com.carrental.modules.ai.itinerary.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.GeminiDailyLimit;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * G4 (RT-ITIN-P2-EXPLAIN) live check, run on request only (`-Dtest=GeminiItineraryExplainerLiveIT` with
 * GEMINI_API_KEY set): one real Gemini call must produce wording that passes the same faithfulness check.
 * Not part of `verify`; without a key it is reported as skipped, never as a pass.
 */
class GeminiItineraryExplainerLiveIT {
    @Test void realGeminiExplainsAValidatedPlanWithOnlyItsOwnFigures() {
        String key = System.getenv("GEMINI_API_KEY");
        assumeTrue(key != null && !key.isBlank(), "GEMINI_API_KEY is not set");
        var diagnostics = new AiDiagnostics();
        var explainer = new GeminiItineraryExplainer(new ObjectMapper(), key,
            System.getenv().getOrDefault("GEMINI_ITINERARY_MODEL", "gemini-3.5-flash-lite"), "gemini",
            new GeminiDailyLimit(Clock.systemUTC(), 1, 12), new AiProviderCapacity(), diagnostics);
        var items = List.of(
            item(1, "loc-a", "Bảo tàng Điêu khắc Chăm", "Bảo tàng", "08:00", "09:30", 90, 0, 12, 5300.0),
            item(2, "loc-b", "Chùa Linh Ứng", "Tâm linh", "09:42", "11:00", 60, 18, 25, 14600.0),
            item(3, "loc-c", "Phố cổ Hội An", "Phố cổ", "11:25", "13:25", 120, 0, null, null));
        var plan = new ItineraryPreviewResponse(Status.VALIDATED,
            new CriteriaInfo("kdrive-itinerary-v1", 1, "2027-01-10", "08:00", "18:00", "loc-a", "Bảo tàng Điêu khắc Chăm", null),
            List.of("loc-a", "loc-b", "loc-c"), items, new Totals(270, 18, 37, 19900.0, 3), "fp-live", List.of(),
            ItineraryPreviewResponse.PLAN_SOURCE_BACKEND_SEARCH, null);

        var result = explainer.explain(plan, AiRequestDeadline.start(AiRequestDeadline.Operation.ITINERARY_PREVIEW));
        var e = result.explanation();
        System.out.println("G4 live explanation: " + e);
        assertEquals("GEMINI", e.source(), "fallback " + e.fallbackReason() + " " + diagnostics.snapshot());
        assertNull(e.fallbackReason());
        assertEquals(List.of("loc-a", "loc-b", "loc-c"), e.stops().stream().map(StopNote::locationId).toList());
        assertEquals(plan.items(), result.items());
        assertTrue(diagnostics.snapshot().stream().allMatch(d -> d.cause() == AiDiagnostics.Cause.SUCCESS));
    }

    private static ScheduleItem item(int order, String id, String name, String category, String arrival, String departure,
                                     int dwell, int wait, Integer travel, Double meters) {
        return new ScheduleItem(order, id, name, category, 16.0, 108.0, arrival, departure, dwell, wait, travel, meters,
            "VERIFIED", null, null, null, null, null, "© OpenStreetMap", "kdrive-itinerary-v1");
    }
}
