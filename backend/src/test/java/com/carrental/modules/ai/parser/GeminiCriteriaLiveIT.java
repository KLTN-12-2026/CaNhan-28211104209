package com.carrental.modules.ai.parser;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.GeminiDailyLimit;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * G2 (RT-GEM-PARSER) live check, run on request only (`-Dtest=GeminiCriteriaLiveIT` with GEMINI_API_KEY set):
 * three real Gemini calls prove Google accepts the converted schema and the shared contract reads the answers.
 * Not part of `verify`; without a key it is reported as skipped, never as a pass.
 */
class GeminiCriteriaLiveIT {
    @Test void realGeminiReadsRentalConflictAndOutOfScope() throws Exception {
        String key = System.getenv("GEMINI_API_KEY");
        assumeTrue(key != null && !key.isBlank(), "GEMINI_API_KEY is not set");
        var diagnostics = new AiDiagnostics();
        var parser = new GeminiCriteriaParser(new ObjectMapper(), key,
            System.getenv().getOrDefault("GEMINI_CHAT_MODEL", "gemini-3.5-flash-lite"),
            new GeminiDailyLimit(Clock.systemUTC(), 3, 12), new AiProviderCapacity(), diagnostics);

        var rental = parser.parse("Thuê xe tự động cho 4 người từ 2027-01-10 đến 2027-01-12, nhận và trả tại Đà Nẵng, ngân sách 3 triệu",
            deadline(), List.of("Đà Nẵng"));
        assertEquals("RECOMMEND_VEHICLE", rental.intent(), rental.toString());
        assertEquals(4, rental.passengers());
        assertEquals(3_000_000L, rental.budgetVndTotal());
        assertEquals("Đà Nẵng", rental.pickupBranchName());
        assertEquals("Đà Nẵng", rental.returnBranchName());
        assertEquals("2027-01-10", rental.pickupDate());
        assertEquals("2027-01-12", rental.returnDate());
        assertEquals("AUTO", rental.transmission());

        var conflict = parser.parse("Cần xe đúng 4 chỗ và đồng thời phải chở 7 người trong cùng chuyến",
            deadline(), List.of());
        assertEquals("NEEDS_CLARIFICATION", conflict.intent(), conflict.toString());

        var outside = parser.parse("Viết giúp tôi một bài thơ về biển", deadline(), List.of());
        assertEquals("OUT_OF_SCOPE", outside.intent(), outside.toString());

        assertTrue(diagnostics.snapshot().stream().allMatch(e -> e.cause() == AiDiagnostics.Cause.SUCCESS
            && e.provider() == AiDiagnostics.Provider.GEMINI), diagnostics.snapshot().toString());
    }

    private static AiRequestDeadline deadline() { return AiRequestDeadline.start(AiRequestDeadline.Operation.CRITERIA_EXTRACTION); }
}
