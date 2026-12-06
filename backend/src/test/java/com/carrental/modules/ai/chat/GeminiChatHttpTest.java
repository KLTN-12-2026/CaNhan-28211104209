package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import com.carrental.modules.ai.*;
import com.carrental.modules.user.service.AccountService;
import com.carrental.security.TokenService;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;

/** Real HTTP/auth/service/quota stack, isolated in-memory H2 and loopback model servers. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.jwt-secret=gemini-chat-http-test-secret-at-least-32-bytes",
    "app.ai-chat-provider=gemini", "GEMINI_API_KEY=fake-http-test-key",
    "app.qwen-parser-enabled=false", "app.ai-criteria-provider=qwen",
    "app.seed-enabled=true", "app.seed-password=GeminiChatOnly123!",
    "spring.datasource.url=jdbc:h2:mem:gemini_chat_http;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "spring.jpa.properties.hibernate.type.preferred_instant_jdbc_type=TIMESTAMP"
})
@Import(GeminiChatHttpTest.Config.class)
class GeminiChatHttpTest {
    static HttpServer geminiStub, qwenStub;
    static final List<JsonNode> REQUESTS = new CopyOnWriteArrayList<>();
    static final AtomicInteger STATUS = new AtomicInteger(200), QWEN_CALLS = new AtomicInteger();
    static final String QUESTION = "Đơn chờ xác nhận được giữ bao lâu?";
    @TestConfiguration static class Config {
        @Bean @Primary Clock geminiTestClock() {
            return Clock.fixed(Instant.parse("2026-11-11T03:00:00Z"), ZoneOffset.UTC);
        }
        @Bean @Primary GeminiChatModel scriptedGemini(ObjectMapper mapper, AiProviderCapacity capacity,
                                                       AiDiagnostics diagnostics) throws Exception {
            geminiStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            geminiStub.createContext("/", exchange -> {
                REQUESTS.add(mapper.readTree(exchange.getRequestBody().readAllBytes()));
                byte[] response = GeminiChatModelTest.envelope(GeminiChatModelTest.ANSWER)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(STATUS.get(), response.length);
                try (var out = exchange.getResponseBody()) { out.write(response); }
            });
            geminiStub.start();
            return new GeminiChatModel(mapper, "fake-http-test-key", GeminiChatModelTest.MODEL,
                URI.create("http://127.0.0.1:" + geminiStub.getAddress().getPort() + "/generateContent"),
                Duration.ofSeconds(3), new GeminiDailyLimit(Clock.systemUTC(), 200, 1000), capacity, diagnostics);
        }
        @Bean QwenChatModel scriptedUnusedQwen(ObjectMapper mapper, AiProviderCapacity capacity,
                                                AiDiagnostics diagnostics) throws Exception {
            qwenStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            qwenStub.createContext("/", exchange -> {
                QWEN_CALLS.incrementAndGet(); exchange.sendResponseHeaders(500, -1); exchange.close();
            });
            qwenStub.start();
            return new QwenChatModel(mapper, URI.create("http://127.0.0.1:" + qwenStub.getAddress().getPort()),
                Duration.ofSeconds(1), "qwen3:4b", capacity, diagnostics);
        }
    }
    @AfterAll static void stop() {
        if (geminiStub != null) geminiStub.stop(0);
        if (qwenStub != null) qwenStub.stop(0);
    }
    @Autowired TestRestTemplate http;
    @Autowired TokenService tokens;
    @Autowired AccountService accounts;
    @Autowired @Qualifier("selectedChatModel") ChatModel selected;
    @Autowired @Qualifier("scriptedGemini") GeminiChatModel scripted;

    HttpHeaders headers() {
        var headers = new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokens.issue(accounts.require("demo-user")));
        return headers;
    }
    ResponseEntity<JsonNode> chat(Object body) {
        return http.exchange("/api/v1/ai/chat", HttpMethod.POST, new HttpEntity<>(body, headers()), JsonNode.class);
    }
    int remaining() {
        var response = http.exchange("/api/v1/ai/quota", HttpMethod.GET, new HttpEntity<>(headers()), JsonNode.class);
        assertEquals(200, response.getStatusCode().value());
        return response.getBody().path("remaining").asInt();
    }

    @Test void selectedGeminiHttpContractPrivacyAndUserQuota() {
        assertSame(scripted, selected, "Spring selects exactly the loopback Gemini bean, never Qwen or the production endpoint");
        assertEquals(10, remaining());
        for (String pii : List.of("a@b.vn", "0901234567", "123456789012")) {
            assertEquals(400, chat(Map.of("message", QUESTION + " " + pii)).getStatusCode().value());
            for (String role : List.of("user", "assistant"))
                assertEquals(400, chat(Map.of("message", QUESTION, "messages",
                    List.of(Map.of("role", role, "text", pii)))).getStatusCode().value());
        }
        assertEquals(0, REQUESTS.size()); assertEquals(10, remaining());
        for (int code : List.of(400, 401, 403, 429, 500)) {
            STATUS.set(code);
            var response = chat(Map.of("message", QUESTION));
            assertEquals(code == 429 ? 429 : 503, response.getStatusCode().value());
            assertTrue(response.getBody().path("message").asText().contains(String.valueOf(code)));
            assertEquals(10, remaining(), "provider failure must release user reservation");
        }
        assertEquals(5, REQUESTS.size());
        STATUS.set(200);
        var answer = chat(Map.of("message", QUESTION, "messages", List.of(
            Map.of("role", "user", "text", "Tôi hỏi về xe"),
            Map.of("role", "assistant", "text", "Bạn cần biết gì?"))));
        assertEquals(200, answer.getStatusCode().value(), String.valueOf(answer.getBody()));
        var body = answer.getBody();
        assertEquals("ANSWER", body.path("intent").asText());
        assertEquals("K-B04", body.path("citations").get(0).path("id").asText());
        assertTrue(body.path("reply").asText().contains("2 giờ"));
        assertTrue(body.path("criteria").isNull());
        assertEquals(9, body.path("quota").path("remaining").asInt());
        assertEquals(9, remaining());
        assertEquals("model", REQUESTS.getLast().path("contents").get(1).path("role").asText());
        var fields = new HashSet<String>(); body.fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("intent", "reply", "citations", "knowledgeVersion", "criteria", "missing",
            "cards", "options", "followUps", "quota"), fields);
        assertEquals(0, QWEN_CALLS.get(), "no Qwen requests on either Gemini success or failure");
        assertFalse(body.toString().contains("fake-http-test-key"));
    }
}
