package com.carrental.modules.ai.chat;

import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * The chat model is {@link GeminiChatModel} (app.ai-chat-provider=gemini, the default) or none at all
 * (app.ai-chat-provider=none: every question answers 503). Any other value stops startup.
 */
@Configuration(proxyBeanMethods = false)
public class ChatModelConfiguration {
    ChatModelConfiguration(@Value("${app.ai-chat-provider:gemini}") String provider) {
        if (!Set.of("gemini", "none").contains(provider))
            throw new IllegalArgumentException("Provider chat phải là gemini hoặc none.");
    }
}
