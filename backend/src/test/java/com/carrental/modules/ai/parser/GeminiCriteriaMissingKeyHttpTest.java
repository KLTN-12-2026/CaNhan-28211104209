package com.carrental.modules.ai.parser;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.user.service.AccountService;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

/**
 * G2 (RT-GEM-PARSER): Gemini is the default criteria reader. Without GEMINI_API_KEY the application still starts,
 * /ai/criteria/parse answers 503 pointing to the form, the customer's question is given back, and Qwen is not used.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.jwt-secret=gemini-criteria-missing-key-secret-at-least-32-bytes",
    "app.ai-criteria-provider=gemini", "GEMINI_API_KEY=", "app.qwen-parser-enabled=true",
    "app.seed-enabled=true", "app.seed-password=GeminiCriteriaKey123!",
    "spring.datasource.url=jdbc:h2:mem:gemini_criteria_missing_key;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
class GeminiCriteriaMissingKeyHttpTest {
    @Autowired TestRestTemplate http;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired @Qualifier("selectedCriteriaParser") CriteriaParser selected;

    HttpHeaders headers() {
        var headers = new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokens.issue(accounts.require("demo-user")));
        return headers;
    }
    int remaining() {
        var response = http.exchange("/api/v1/ai/quota", HttpMethod.GET, new HttpEntity<>(headers()), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        return response.getBody().path("remaining").asInt();
    }

    @Test void applicationStartsParseIs503AndTheQuestionIsGivenBack() {
        var gemini = assertInstanceOf(GeminiCriteriaParser.class, selected, "Qwen is enabled but not selected");
        assertFalse(gemini.configured());

        var health = http.getForEntity("/api/v1/health", JsonNode.class);
        assertEquals(200, health.getStatusCode().value());
        assertEquals("gemini", health.getBody().path("ai").path("criteria").path("provider").asText());
        assertEquals("NOT_CONFIGURED", health.getBody().path("ai").path("criteria").path("readiness").asText());

        assertEquals(10, remaining());
        var response = http.exchange("/api/v1/ai/criteria/parse", HttpMethod.POST,
            new HttpEntity<>(Map.of("text", "Thuê xe 4 chỗ nhận ở Đà Nẵng"), headers()), JsonNode.class);
        assertEquals(503, response.getStatusCode().value());
        assertEquals(GeminiCriteriaParser.NOT_CONFIGURED, response.getBody().path("message").asText());
        assertEquals(10, remaining(), "an unconfigured reader must not spend the customer's question");
    }
}
