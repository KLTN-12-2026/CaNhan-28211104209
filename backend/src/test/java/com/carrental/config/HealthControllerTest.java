package com.carrental.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HealthControllerTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void disabledProvidersAreReportedWithoutClaimingReadiness() throws Exception {
        var health = new HealthController("none", false, "none", "gemini-3.5-flash-lite", "").health();
        var document = json.valueToTree(health);

        assertEquals("UP", document.path("status").asText());
        assertEquals("none", document.path("ai").path("chat").path("provider").asText());
        assertEquals("NONE", document.path("ai").path("chat").path("model").asText());
        assertEquals("DISABLED", document.path("ai").path("chat").path("readiness").asText());
        assertEquals("DISABLED", document.path("ai").path("criteria").path("readiness").asText());
        assertFalse(document.path("ai").path("gemini").path("configuredEnabled").asBoolean());
        assertEquals("DISABLED", document.path("ai").path("gemini").path("readiness").asText());
        assertFalse(document.path("ai").path("osrm").path("routePreviewEnabled").asBoolean());
        assertEquals("NOT_CHECKED", document.path("ai").path("osrm").path("readiness").asText());
    }

    @Test
    void removedLocalProviderIsNeverReported() throws Exception {
        // RM-QWEN (05/12/2026): the local Qwen/Ollama provider was removed; health has no qwen section and an old
        // value is only UNSUPPORTED.
        var document = json.readTree(json.writeValueAsString(
            new HealthController("qwen", false, "qwen", "gemini-3.5-flash-lite", "").health()));
        assertTrue(document.path("ai").path("qwen").isMissingNode());
        assertEquals("UNSUPPORTED", document.path("ai").path("chat").path("provider").asText());
        assertEquals("UNSUPPORTED", document.path("ai").path("chat").path("model").asText());
        assertEquals("DISABLED", document.path("ai").path("chat").path("readiness").asText());
        assertEquals("UNSUPPORTED", document.path("ai").path("criteria").path("provider").asText());
        assertFalse(document.path("ai").path("gemini").path("configuredEnabled").asBoolean());
    }

    @Test
    void enabledMeansConfiguredOnlyAndSecretsAreNeverReflected() throws Exception {
        String response = json.writeValueAsString(
            new HealthController("gemini", true, "gemini", "gemini-3.5-flash-lite", "AIza-sentinel-key").health());
        var document = json.readTree(response);

        assertEquals("NOT_CHECKED", document.path("ai").path("gemini").path("readiness").asText());
        assertTrue(document.path("ai").path("osrm").path("routePreviewEnabled").asBoolean());
        assertFalse(response.contains("AIza-sentinel-key"));
        assertFalse(response.contains("127.0.0.1"));
    }

    @Test
    void chatReportsGeminiDefaultAndWhetherAKeyIsSetButNeverTheKey() throws Exception {
        // G1 (RT-GEM-CHAT): Gemini is the production chat model; a missing key is visible as NOT_CONFIGURED.
        var missing = json.readTree(json.writeValueAsString(
            new HealthController("none", false, "gemini", "gemini-3.5-flash-lite", " ").health()));
        assertEquals("gemini", missing.path("ai").path("chat").path("provider").asText());
        assertEquals("gemini-3.5-flash-lite", missing.path("ai").path("chat").path("model").asText());
        assertEquals("NOT_CONFIGURED", missing.path("ai").path("chat").path("readiness").asText());

        String response = json.writeValueAsString(
            new HealthController("none", false, "gemini", "gemini-3.5-flash-lite", "AIza-health-key-sentinel").health());
        var document = json.readTree(response);
        assertEquals("NOT_CHECKED", document.path("ai").path("chat").path("readiness").asText(), "a key is not a reachability claim");
        assertFalse(response.contains("health-key-sentinel"));

        var odd = json.writeValueAsString(
            new HealthController("private-criteria-sentinel", false, "private-provider-sentinel", "../private-model", "").health());
        assertTrue(odd.contains("UNSUPPORTED"));
        assertFalse(odd.contains("private-provider-sentinel") || odd.contains("private-model") || odd.contains("private-criteria-sentinel"));
        var badModel = json.writeValueAsString(
            new HealthController("none", false, "gemini", "private-token-sentinel", "").health());
        assertFalse(badModel.contains("private-token-sentinel"));
    }

    @Test
    void criteriaReaderDefaultsToGeminiAndSharesTheKeyStatus() throws Exception {
        // G2 (RT-GEM-PARSER): the recommendation form's reader; Gemini counts as configured for chat or criteria.
        var missing = json.readTree(json.writeValueAsString(
            new HealthController("gemini", false, "none", "gemini-3.5-flash-lite", "").health()));
        assertEquals("gemini", missing.path("ai").path("criteria").path("provider").asText());
        assertEquals("NOT_CONFIGURED", missing.path("ai").path("criteria").path("readiness").asText());
        assertTrue(missing.path("ai").path("gemini").path("configuredEnabled").asBoolean());
        assertEquals("NOT_CONFIGURED", missing.path("ai").path("gemini").path("readiness").asText());
        var keyed = json.readTree(json.writeValueAsString(
            new HealthController("gemini", false, "none", "gemini-3.5-flash-lite", "AIza-x").health()));
        assertEquals("NOT_CHECKED", keyed.path("ai").path("criteria").path("readiness").asText());
        var off = json.readTree(json.writeValueAsString(
            new HealthController("none", false, "none", "gemini-3.5-flash-lite", "AIza-x").health()));
        assertEquals("DISABLED", off.path("ai").path("criteria").path("readiness").asText(), "reader turned off");
        assertFalse(off.path("ai").path("gemini").path("configuredEnabled").asBoolean());
    }
}
