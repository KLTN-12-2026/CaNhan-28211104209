package com.carrental.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HealthControllerTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void disabledProvidersAreReportedWithoutClaimingReadiness() throws Exception {
        var health = new HealthController(false, "qwen", false, "qwen3:8b", "qwen", "gemini-3.5-flash-lite", "").health();
        var document = json.valueToTree(health);

        assertEquals("UP", document.path("status").asText());
        assertFalse(document.path("ai").path("qwen").path("configuredEnabled").asBoolean());
        assertEquals("DISABLED", document.path("ai").path("qwen").path("readiness").asText());
        assertEquals("DISABLED", document.path("ai").path("gemini").path("readiness").asText());
        assertFalse(document.path("ai").path("osrm").path("routePreviewEnabled").asBoolean());
        assertEquals("NOT_CHECKED", document.path("ai").path("osrm").path("readiness").asText());
    }

    @Test
    void enabledMeansConfiguredOnlyAndUnrecognizedModelIsNeverReflected() throws Exception {
        var health = new HealthController(true, "gemini", true, "private-token-sentinel", "qwen", "gemini-3.5-flash-lite", "AIza-sentinel-key").health();
        String response = json.writeValueAsString(health);
        var document = json.readTree(response);

        assertEquals("NOT_CHECKED", document.path("ai").path("qwen").path("readiness").asText());
        assertEquals("NOT_CHECKED", document.path("ai").path("gemini").path("readiness").asText());
        assertTrue(document.path("ai").path("osrm").path("routePreviewEnabled").asBoolean());
        assertEquals("UNSUPPORTED", document.path("ai").path("qwen").path("configuredModel").asText());
        assertFalse(response.contains("private-token-sentinel") || response.contains("AIza-sentinel-key"));
        assertFalse(response.contains("127.0.0.1"));
    }

    @Test
    void chatReportsGeminiDefaultAndWhetherAKeyIsSetButNeverTheKey() throws Exception {
        // G1 (RT-GEM-CHAT): Gemini is the production chat model; a missing key is visible as NOT_CONFIGURED.
        var missing = json.readTree(json.writeValueAsString(
            new HealthController(false, "qwen", false, "qwen3:4b", "gemini", "gemini-3.5-flash-lite", " ").health()));
        assertEquals("gemini", missing.path("ai").path("chat").path("provider").asText());
        assertEquals("gemini-3.5-flash-lite", missing.path("ai").path("chat").path("model").asText());
        assertEquals("NOT_CONFIGURED", missing.path("ai").path("chat").path("readiness").asText());

        String response = json.writeValueAsString(
            new HealthController(false, "qwen", false, "qwen3:4b", "gemini", "gemini-3.5-flash-lite", "AIza-health-key-sentinel").health());
        var document = json.readTree(response);
        assertEquals("NOT_CHECKED", document.path("ai").path("chat").path("readiness").asText(), "a key is not a reachability claim");
        assertFalse(response.contains("health-key-sentinel"));

        var qwen = json.readTree(json.writeValueAsString(
            new HealthController(true, "qwen", false, "qwen3:8b", "qwen", "gemini-3.5-flash-lite", "").health()));
        assertEquals("qwen", qwen.path("ai").path("chat").path("provider").asText());
        assertEquals("qwen3:8b", qwen.path("ai").path("chat").path("model").asText());
        assertEquals("NOT_CHECKED", qwen.path("ai").path("chat").path("readiness").asText());

        var odd = json.writeValueAsString(
            new HealthController(false, "private-criteria-sentinel", false, "qwen3:8b", "private-provider-sentinel", "../private-model", "").health());
        assertTrue(odd.contains("UNSUPPORTED"));
        assertFalse(odd.contains("private-provider-sentinel") || odd.contains("private-model") || odd.contains("private-criteria-sentinel"));
    }

    @Test
    void criteriaReaderDefaultsToGeminiAndSharesTheKeyStatus() throws Exception {
        // G2 (RT-GEM-PARSER): the recommendation form's reader; Gemini counts as configured for chat or criteria.
        var missing = json.readTree(json.writeValueAsString(
            new HealthController(false, "gemini", false, "qwen3:4b", "qwen", "gemini-3.5-flash-lite", "").health()));
        assertEquals("gemini", missing.path("ai").path("criteria").path("provider").asText());
        assertEquals("NOT_CONFIGURED", missing.path("ai").path("criteria").path("readiness").asText());
        assertTrue(missing.path("ai").path("gemini").path("configuredEnabled").asBoolean());
        assertEquals("NOT_CONFIGURED", missing.path("ai").path("gemini").path("readiness").asText());
        var keyed = json.readTree(json.writeValueAsString(
            new HealthController(false, "gemini", false, "qwen3:4b", "qwen", "gemini-3.5-flash-lite", "AIza-x").health()));
        assertEquals("NOT_CHECKED", keyed.path("ai").path("criteria").path("readiness").asText());
        var qwen = json.readTree(json.writeValueAsString(
            new HealthController(false, "qwen", false, "qwen3:4b", "qwen", "gemini-3.5-flash-lite", "AIza-x").health()));
        assertEquals("DISABLED", qwen.path("ai").path("criteria").path("readiness").asText(), "qwen reader with Qwen off");
        assertFalse(qwen.path("ai").path("gemini").path("configuredEnabled").asBoolean());
    }
}
