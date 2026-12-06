package com.carrental.modules.ai.parser;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

/**
 * G2 (RT-GEM-PARSER): the criteria reader defaults to Gemini; qwen stays selectable; an unknown value stops
 * startup. Test suites pin qwen in test application.properties, so this class runs without that file.
 */
class CriteriaProviderSelectionTest {
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
            .withUserConfiguration(CriteriaParserConfiguration.class, GeminiCriteriaParser.class, QwenCriteriaParser.class)
            .withBean(ObjectMapper.class, ObjectMapper::new).withBean(AiProviderCapacity.class)
            .withBean(AiDiagnostics.class).withBean(GeminiDailyLimit.class, () -> new GeminiDailyLimit(Clock.systemUTC(), 450));
    }

    @Test void applicationYmlDefaultsTheCriteriaReaderToGemini() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        var app = yaml.getObject();
        assertNotNull(app);
        assertEquals("${AI_CRITERIA_PROVIDER:gemini}", app.getProperty("app.ai-criteria-provider"));
        assertNull(app.getProperty("app.gemini-parser-enabled"), "the old switch is gone");
    }

    @Test void noProviderSettingSelectsGeminiAndNoQwenBean() {
        runner().withPropertyValues("GEMINI_API_KEY=fake-default-test-key").run(context -> {
            assertNull(context.getStartupFailure());
            var selected = context.getBean("selectedCriteriaParser", CriteriaParser.class);
            var gemini = assertInstanceOf(GeminiCriteriaParser.class, selected);
            assertTrue(gemini.configured());
            assertTrue(context.getBeansOfType(QwenCriteriaParser.class).isEmpty());
        });
    }

    @Test void missingKeyStillStartsButStaysUnconfigured() {
        runner().run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(((GeminiCriteriaParser) context.getBean("selectedCriteriaParser")).configured());
        });
    }

    @Test void qwenIsSelectableAndGeminiIsThenNotCreated() {
        runner().withPropertyValues("app.ai-criteria-provider=qwen", "app.qwen-parser-enabled=true",
                "GEMINI_API_KEY=fake-default-test-key").run(context -> {
            assertNull(context.getStartupFailure());
            assertInstanceOf(QwenCriteriaParser.class, context.getBean("selectedCriteriaParser", CriteriaParser.class));
            assertTrue(context.getBeansOfType(GeminiCriteriaParser.class).isEmpty(), "no Gemini fallback bean");
        });
    }

    @Test void qwenChosenButDisabledLeavesNoReader() {
        runner().withPropertyValues("app.ai-criteria-provider=qwen").run(context -> {
            assertNull(context.getStartupFailure());
            assertTrue(context.getBeansOfType(CriteriaParser.class).isEmpty(), "service answers 503 form instead");
        });
    }

    @Test void unknownProviderFailsStartup() {
        runner().withPropertyValues("app.ai-criteria-provider=openai").run(context ->
            assertNotNull(context.getStartupFailure()));
    }

    @Test void geminiSchemaReplacesIntegerEnumAndOneOf() {
        var schema = CriteriaExtractionContract.schema("4 người, ngân sách 3 triệu, nhận Đà Nẵng", List.of("Đà Nẵng"));
        assertTrue(schema.containsKey("oneOf"));
        @SuppressWarnings("unchecked")
        var gemini = (Map<String, Object>) CriteriaExtractionContract.forGemini(schema);
        assertFalse(gemini.containsKey("oneOf"));
        assertEquals(2, ((List<?>) gemini.get("anyOf")).size());
        String text = gemini.toString();
        assertFalse(text.contains("oneOf"));
        var budget = Map.of("type", List.of("integer", "null"), "enum", Collections.singletonList(3000000L));
        assertEquals(Map.of("type", "integer", "minimum", 3000000L, "maximum", 3000000L),
            CriteriaExtractionContract.forGemini(budget), "the enum forbade null, so the converted schema does too");
        assertEquals(Map.of("type", List.of("integer", "null"), "minimum", 7L, "maximum", 7L),
            CriteriaExtractionContract.forGemini(Map.of("type", List.of("integer", "null"), "enum", Arrays.asList(7L, null))));
        assertEquals(Map.of("type", "null"),
            CriteriaExtractionContract.forGemini(Map.of("type", List.of("integer", "null"), "enum", Collections.singletonList(null))));
        var strings = Map.of("type", List.of("string", "null"), "enum", Arrays.asList("Đà Nẵng", null));
        assertEquals(strings, CriteriaExtractionContract.forGemini(strings), "string enums pass unchanged");
        assertThrows(IllegalArgumentException.class, () ->
            CriteriaExtractionContract.forGemini(Map.of("type", "integer", "enum", List.of(1, 2))));
    }

    @Test void qwenAndGeminiShareThePromptAndSchemaContent() {
        var text = "4 người, ngân sách 3 triệu, nhận Đà Nẵng";
        assertEquals(CriteriaExtractionContract.DECISION_PROMPT + CriteriaExtractionContract.SYSTEM_PROMPT,
            CriteriaExtractionContract.prompt(List.of("Đà Nẵng")));
        assertEquals(CriteriaExtractionContract.SYSTEM_PROMPT, CriteriaExtractionContract.prompt(null));
        var plain = CriteriaExtractionContract.schema(text, null);
        assertEquals(plain, CriteriaExtractionContract.forGemini(plain), "no integer enum or oneOf without branches");
    }
}
