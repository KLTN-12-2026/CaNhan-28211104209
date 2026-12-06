package com.carrental.config;

import com.carrental.modules.ai.AiDiagnostics;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final boolean qwenEnabled;
    private final boolean geminiEnabled;
    private final boolean geminiKeySet;
    private final String criteriaProvider;
    private final boolean routePreviewEnabled;
    private final String qwenModel;
    private final String chatProvider;
    private final String chatModel;
    private final String chatReadiness;

    public HealthController(
            @Value("${app.qwen-parser-enabled:false}") boolean qwenEnabled,
            @Value("${app.ai-criteria-provider:gemini}") String criteriaProvider,
            @Value("${app.ai-routing-enabled:false}") boolean routePreviewEnabled,
            @Value("${app.qwen-model:qwen3:4b}") String qwenModel,
            @Value("${app.ai-chat-provider:gemini}") String chatProvider,
            @Value("${app.gemini-chat-model:gemini-3.5-flash-lite}") String geminiChatModel,
            @Value("${app.gemini-api-key:${GEMINI_API_KEY:}}") String geminiKey) {
        this.qwenEnabled = qwenEnabled;
        this.criteriaProvider = "qwen".equals(criteriaProvider) ? "qwen" : "gemini".equals(criteriaProvider) ? "gemini" : "UNSUPPORTED";
        this.geminiKeySet = geminiKey != null && !geminiKey.isBlank();
        this.routePreviewEnabled = routePreviewEnabled;
        this.qwenModel = switch (AiDiagnostics.modelLabel(qwenModel)) {
            case QWEN3_8B -> "qwen3:8b";
            case QWEN3_4B -> "qwen3:4b";
            default -> "UNSUPPORTED";
        };
        // G1: which model answers the chat; the key itself is never exposed, only whether one is set.
        this.chatProvider = "qwen".equals(chatProvider) ? "qwen" : "gemini".equals(chatProvider) ? "gemini" : "UNSUPPORTED";
        this.chatModel = switch (this.chatProvider) {
            case "qwen" -> this.qwenModel;
            case "gemini" -> geminiChatModel != null && geminiChatModel.matches("gemini-[a-z0-9.-]{1,80}") ? geminiChatModel : "UNSUPPORTED";
            default -> "UNSUPPORTED";
        };
        this.chatReadiness = switch (this.chatProvider) {
            case "qwen" -> readiness(qwenEnabled);
            case "gemini" -> geminiKeySet ? "NOT_CHECKED" : "NOT_CONFIGURED";
            default -> "DISABLED";
        };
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
                "qwen", Map.of(
                    "configuredEnabled", qwenEnabled,
                    "configuredModel", qwenModel,
                    "readiness", readiness(qwenEnabled)
                ),
                "criteria", Map.of(
                    "provider", criteriaProvider,
                    "readiness", switch (criteriaProvider) {
                        case "qwen" -> readiness(qwenEnabled);
                        case "gemini" -> geminiKeySet ? "NOT_CHECKED" : "NOT_CONFIGURED";
                        default -> "DISABLED";
                    }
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

    private static String readiness(boolean enabled) {
        return enabled ? "NOT_CHECKED" : "DISABLED";
    }
}
