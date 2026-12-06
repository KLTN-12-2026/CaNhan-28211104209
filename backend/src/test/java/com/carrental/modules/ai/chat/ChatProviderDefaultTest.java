package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

/**
 * G1 (RT-GEM-CHAT): production chat defaults to Gemini. Test suites turn the model off (none) in test
 * application.properties, so this class checks the production default without that file.
 */
class ChatProviderDefaultTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
            .withUserConfiguration(ChatModelConfiguration.class, GeminiChatModel.class)
            .withBean(ObjectMapper.class, ObjectMapper::new).withBean(AiProviderCapacity.class)
            .withBean(AiDiagnostics.class).withBean(GeminiDailyLimit.class, () -> new GeminiDailyLimit(Clock.systemUTC(), 450));
    }

    @Test void applicationYmlDefaultsToGeminiFlashLiteUnderTheFreeTier() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        var app = yaml.getObject();
        assertNotNull(app);
        assertEquals("${AI_CHAT_PROVIDER:gemini}", app.getProperty("app.ai-chat-provider"));
        assertEquals("${GEMINI_CHAT_MODEL:gemini-3.5-flash-lite}", app.getProperty("app.gemini-chat-model"));
        assertEquals("${GEMINI_DAILY_LIMIT:450}", app.getProperty("app.gemini-daily-limit"));
        assertEquals("${GEMINI_PER_MINUTE_LIMIT:12}", app.getProperty("app.gemini-per-minute-limit"));
    }

    @Test void noProviderSettingSelectsGemini() {
        runner().withPropertyValues("GEMINI_API_KEY=fake-default-test-key").run(context -> {
            assertNull(context.getStartupFailure());
            var selected = context.getBean(ChatModel.class);
            assertInstanceOf(GeminiChatModel.class, selected);
            assertEquals("gemini-3.5-flash-lite", selected.model());
            assertTrue(((GeminiChatModel) selected).configured());
        });
    }

    @Test void noneTurnsTheChatModelOff() {
        runner().withPropertyValues("app.ai-chat-provider=none", "GEMINI_API_KEY=fake-default-test-key").run(context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(ChatModel.class).isEmpty(), "no chat model when none is chosen");
        });
    }

    @Test void unknownProviderFailsStartup() {
        // RM-QWEN (05/12/2026): the local Qwen provider was removed; qwen is now an unknown value like any other.
        for (String provider : java.util.List.of("openai", "qwen"))
            runner().withPropertyValues("app.ai-chat-provider=" + provider).run(context ->
                assertNotNull(context.getStartupFailure(), provider));
    }
}
