package com.carrental.modules.ai.parser;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class CriteriaParserConfiguration {
    /**
     * G2 (RT-GEM-PARSER): select the criteria reader once at startup (default gemini). A failing selected
     * provider never calls the other one; qwen still needs app.qwen-parser-enabled=true.
     */
    @Bean
    CriteriaParser selectedCriteriaParser(@Value("${app.ai-criteria-provider:gemini}") String provider,
                                          ObjectProvider<QwenCriteriaParser> qwen, ObjectProvider<GeminiCriteriaParser> gemini) {
        return switch (provider) {
            case "qwen" -> qwen.getIfAvailable();
            case "gemini" -> gemini.getObject();
            default -> throw new IllegalArgumentException("Provider đọc nhu cầu phải là gemini hoặc qwen.");
        };
    }
}
