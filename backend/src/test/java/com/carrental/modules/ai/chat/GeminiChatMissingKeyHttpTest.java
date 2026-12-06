package com.carrental.modules.ai.chat;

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
 * G1 (RT-GEM-CHAT): Gemini is the default chat model. Without GEMINI_API_KEY the whole application still starts,
 * the chat answers 503 with a clear reason, the customer's question is given back, and Qwen is never called.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.jwt-secret=gemini-missing-key-test-secret-at-least-32-bytes",
    "app.ai-chat-provider=gemini", "GEMINI_API_KEY=",
    "app.qwen-parser-enabled=false", "app.ai-criteria-provider=qwen",
    "app.seed-enabled=true", "app.seed-password=GeminiMissingKey123!",
    "spring.datasource.url=jdbc:h2:mem:gemini_missing_key;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
class GeminiChatMissingKeyHttpTest {
    @Autowired TestRestTemplate http;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired @Qualifier("selectedChatModel") ChatModel selected;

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

    @Test void applicationStartsChatIs503AndTheQuestionIsGivenBack() {
        assertInstanceOf(GeminiChatModel.class, selected);
        assertFalse(((GeminiChatModel) selected).configured());

        var health = http.getForEntity("/api/v1/health", JsonNode.class);
        assertEquals(200, health.getStatusCode().value());
        assertEquals("gemini", health.getBody().path("ai").path("chat").path("provider").asText());
        assertEquals("NOT_CONFIGURED", health.getBody().path("ai").path("chat").path("readiness").asText());

        assertEquals(10, remaining());
        var response = http.exchange("/api/v1/ai/chat", HttpMethod.POST,
            new HttpEntity<>(Map.of("message", "Đơn chờ xác nhận được giữ bao lâu?"), headers()), JsonNode.class);
        assertEquals(503, response.getStatusCode().value());
        assertEquals(GeminiChatModel.NOT_CONFIGURED, response.getBody().path("message").asText());
        assertEquals(10, remaining(), "an unconfigured model must not spend the customer's question");
    }
}
