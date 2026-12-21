package com.carrental;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** AICI (15/12/2026): which observed turns stop a live evaluation run before the next case spends more quota. */
class AiChatEvaluationBudgetStopTest {
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode obs(String text) throws Exception { return json.readTree(text); }

    @Test
    void a429FromKdriveOrGoogleStopsTheRun() throws Exception {
        assertEquals("HTTP_429", AiChatEvaluationIT.budgetReason(obs("{\"status\":429,\"body\":{}}")));
    }

    @Test
    void aConfirmationThatRanOutOfAllowanceStopsTheRunThoughTheAnswerIs200() throws Exception {
        assertEquals("UNAVAILABLE:DAILY_LIMIT", AiChatEvaluationIT.budgetReason(
            obs("{\"status\":200,\"trace\":{\"confirm\":\"UNAVAILABLE:DAILY_LIMIT\",\"guards\":[]}}")));
        assertEquals("UNAVAILABLE:QUOTA", AiChatEvaluationIT.budgetReason(
            obs("{\"status\":200,\"trace\":{\"confirm\":\"UNAVAILABLE:QUOTA\",\"guards\":[]}}")));
        // The per-minute limit refusing the confirmation also turns into a 200 "no information".
        assertEquals("UNAVAILABLE:CAPACITY", AiChatEvaluationIT.budgetReason(
            obs("{\"status\":200,\"trace\":{\"confirm\":\"UNAVAILABLE:CAPACITY\",\"guards\":[]}}")));
    }

    @Test
    void anAnswerFromTheFailureFallbackStopsTheRun() throws Exception {
        assertEquals("MODEL_FAILURE_FALLBACK", AiChatEvaluationIT.budgetReason(
            obs("{\"status\":200,\"trace\":{\"guards\":[\"SEARCH_BY_BACKEND\",\"MODEL_FAILURE_FALLBACK\"]}}")));
    }

    @Test
    void ordinaryAnswersErrorsAndOtherConfirmFailuresGoOn() throws Exception {
        assertNull(AiChatEvaluationIT.budgetReason(obs("{\"status\":200,\"trace\":{\"confirm\":\"CONFIRMED\",\"guards\":[\"CLEAR_MATCH\"]}}")));
        assertNull(AiChatEvaluationIT.budgetReason(obs("{\"status\":200,\"trace\":{\"confirm\":\"UNAVAILABLE:PROVIDER_TIMEOUT\"}}")));
        assertNull(AiChatEvaluationIT.budgetReason(obs("{\"status\":503,\"body\":{}}")));
        assertNull(AiChatEvaluationIT.budgetReason(obs("{\"status\":\"TIMEOUT\"}")));
        assertNull(AiChatEvaluationIT.budgetReason(obs("{\"status\":200}")));
        assertNull(AiChatEvaluationIT.budgetReason(null));
        assertNull(AiChatEvaluationIT.budgetReason(json.missingNode()));
    }
}
