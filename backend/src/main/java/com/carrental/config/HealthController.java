package com.carrental.config;

import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final boolean geminiEnabled;
    private final boolean geminiKeySet;
    private final String criteriaProvider;
    private final boolean routePreviewEnabled;
    private final String chatProvider;
    private final String chatModel;
    private final String chatReadiness;

    public HealthController(
            @Value("${app.ai-criteria-provider:gemini}") String criteriaProvider,
            @Value("${app.ai-routing-enabled:false}") boolean routePreviewEnabled,
            @Value("${app.ai-chat-provider:gemini}") String chatProvider,
            @Value("${app.gemini-chat-model:gemini-3.5-flash-lite}") String geminiChatModel,
            @Value("${app.gemini-api-key:${GEMINI_API_KEY:}}") String geminiKey) {
        this.criteriaProvider = provider(criteriaProvider);
        this.geminiKeySet = geminiKey != null && !geminiKey.isBlank();
        this.routePreviewEnabled = routePreviewEnabled;
        // G1: which model answers the chat; the key itself is never exposed, only whether one is set.
        this.chatProvider = provider(chatProvider);
        this.chatModel = "gemini".equals(this.chatProvider) && geminiChatModel != null
            && geminiChatModel.matches("gemini-[a-z0-9.-]{1,80}") ? geminiChatModel
            : "none".equals(this.chatProvider) ? "NONE" : "UNSUPPORTED";
        this.chatReadiness = readiness(this.chatProvider);
        // G2: Gemini is configured when the chat or the criteria reader uses it.
        this.geminiEnabled = "gemini".equals(this.chatProvider) || "gemini".equals(this.criteriaProvider);
    }

    @GetMapping("/api/v1/health")
    public Map<String, Object> health() {
        return Map.of(
            "status", "UP",
            "ai", Map.of(
                "chat", Map.of(
                    "provider", chatProvider,
                    "model", chatModel,
                    "readiness", chatReadiness
                ),
                "criteria", Map.of(
                    "provider", criteriaProvider,
                    "readiness", readiness(criteriaProvider)
                ),
                "gemini", Map.of(
                    "configuredEnabled", geminiEnabled,
                    "readiness", !geminiEnabled ? "DISABLED" : geminiKeySet ? "NOT_CHECKED" : "NOT_CONFIGURED"
                ),
                "osrm", Map.of(
                    "routePreviewEnabled", routePreviewEnabled,
                    "readiness", "NOT_CHECKED"
                )
            )
        );
    }

    private static String provider(String configured) {
        return "gemini".equals(configured) || "none".equals(configured) ? configured : "UNSUPPORTED";
    }

    private String readiness(String provider) {
        return "gemini".equals(provider) ? geminiKeySet ? "NOT_CHECKED" : "NOT_CONFIGURED" : "DISABLED";
    }
}
