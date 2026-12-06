package com.carrental.modules.ai.parser;

import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * G2 (RT-GEM-PARSER): the criteria reader is {@link GeminiCriteriaParser} (app.ai-criteria-provider=gemini, the
 * default) or none at all (app.ai-criteria-provider=none: the form is the only way in). Any other value stops startup.
 */
@Configuration(proxyBeanMethods = false)
public class CriteriaParserConfiguration {
    CriteriaParserConfiguration(@Value("${app.ai-criteria-provider:gemini}") String provider) {
        if (!Set.of("gemini", "none").contains(provider))
            throw new IllegalArgumentException("Provider đọc nhu cầu phải là gemini hoặc none.");
    }
}
