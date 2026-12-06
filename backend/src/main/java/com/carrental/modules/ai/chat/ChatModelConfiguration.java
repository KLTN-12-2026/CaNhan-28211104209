package com.carrental.modules.ai.chat;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ChatModelConfiguration {
    /** Select once at startup (default gemini since G1); a failing selected provider can never invoke the other one. */
    @Bean
    ChatModel selectedChatModel(@Value("${app.ai-chat-provider:gemini}") String provider,
                               ObjectProvider<QwenChatModel> qwen, ObjectProvider<GeminiChatModel> gemini) {
        return switch (provider) {
            case "qwen" -> qwen.getIfAvailable();
            case "gemini" -> gemini.getObject();
            default -> throw new IllegalArgumentException("Provider chat phải là qwen hoặc gemini.");
        };
    }
}
