package com.carrental.modules.ai.parser;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.GeminiDailyLimit;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** G2 (RT-GEM-PARSER): Gemini criteria reader over a loopback stub; no request leaves 127.0.0.1. */
class GeminiCriteriaParserTest {
    private static final String KEY = "synthetic-test-key";
    private static final String MODEL = "gemini-3.5-flash-lite";
    private final ObjectMapper json = new ObjectMapper();
    private AiDiagnostics diagnostics = new AiDiagnostics();
    private final AiProviderCapacity capacity = new AiProviderCapacity();
    private HttpServer server;
    private final AtomicInteger calls = new AtomicInteger();
    private String requestBody, requestKey, requestPath;
    private URI endpoint;

    @AfterEach void stop() { if (server != null) server.stop(0); }

    private URI serve(int status, String response) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> { try {
            calls.incrementAndGet();
            requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requestKey = exchange.getRequestHeaders().getFirst("x-goog-api-key");
            requestPath = exchange.getRequestURI().toString();
            if (response.equals("SLOW")) Thread.sleep(350);
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes);
        } catch (Exception ignored) { } finally { exchange.close(); } });
        server.start();
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/model");
        return endpoint;
    }

    private GeminiCriteriaParser parser(int status, String response) throws Exception {
        return parser(status, response, Duration.ofSeconds(2), new GeminiDailyLimit(Clock.systemUTC(), 450, 1000));
    }

    private GeminiCriteriaParser parser(int status, String response, Duration timeout, GeminiDailyLimit daily) throws Exception {
        return new GeminiCriteriaParser(json, KEY, MODEL, serve(status, response), timeout, daily, capacity, diagnostics);
    }

    private String envelope(String text) throws Exception {
        return json.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
            "content", Map.of("role", "model", "parts", List.of(Map.of("text", text, "thoughtSignature", "opaque")))))));
    }

    private String valid() {
        return "{\"intent\":\"RECOMMEND_VEHICLE\",\"pickupDate\":null,\"returnDate\":null,\"pickupBranchName\":\"Đà Nẵng\","
            + "\"returnBranchName\":null,\"transmission\":null,\"passengers\":4,\"budgetVndTotal\":3000000,"
            + "\"unresolvedFields\":[\"pickupDate\",\"returnDate\"],\"conflicts\":[]}";
    }

    private static AiRequestDeadline deadline() { return AiRequestDeadline.start(AiRequestDeadline.Operation.CRITERIA_EXTRACTION); }

    private int status(GeminiCriteriaParser p, String text, List<String> branches) {
        return assertThrows(DomainException.class, () -> p.parse(text, deadline(), branches)).status.value();
    }

    /** Diagnostics aggregate by key, so check that the expected cause was recorded and nothing else. */
    private void assertOnlyCause(AiDiagnostics.Cause expected, String message) {
        var causes = diagnostics.snapshot().stream().map(AiDiagnostics.Event::cause).distinct().toList();
        assertEquals(List.of(expected), causes, message);
    }

    @Test void rentalAnswerUsesSharedContractAndKeyHeaderOnly() throws Exception {
        var p = parser(200, envelope("{\"decision\":\"RENTAL\",\"extraction\":" + valid() + "}"));
        var result = p.parse("4 người, ngân sách 3 triệu, nhận Đà Nẵng", deadline(), List.of("Đà Nẵng"));
        assertEquals("RECOMMEND_VEHICLE", result.intent());
        assertEquals(4, result.passengers()); assertEquals(3000000, result.budgetVndTotal());
        assertEquals("Đà Nẵng", result.pickupBranchName()); assertNull(result.pickupDate());
        assertEquals(1, calls.get()); assertEquals(KEY, requestKey); assertFalse(requestPath.contains("key"));
        var body = json.readTree(requestBody);
        assertFalse(body.has("tools"));
        assertEquals(CriteriaExtractionContract.prompt(List.of("Đà Nẵng")), body.at("/systemInstruction/parts/0/text").asText());
        assertTrue(body.at("/systemInstruction/parts/0/text").asText().startsWith("Trước tiên chọn decision"));
        assertEquals("4 người, ngân sách 3 triệu, nhận Đà Nẵng", body.at("/contents/0/parts/0/text").asText());
        var config = body.path("generationConfig");
        assertEquals("application/json", config.path("responseMimeType").asText());
        assertEquals(1, config.path("candidateCount").asInt());
        assertEquals(1024, config.path("maxOutputTokens").asInt());
        var schema = config.path("responseJsonSchema");
        assertFalse(schema.has("oneOf")); assertEquals(2, schema.path("anyOf").size());
        var properties = schema.at("/anyOf/1/properties/extraction/properties");
        assertEquals(json.readTree("[\"Đà Nẵng\"]"), properties.at("/pickupBranchName/enum"));
        assertEquals(json.readTree("[\"Đà Nẵng\",null]"), properties.at("/returnBranchName/enum"));
        assertFalse(requestBody.contains("\"enum\":[3000000"), "integer enum is refused by Gemini");
        assertOnlyCause(AiDiagnostics.Cause.SUCCESS, null);
        assertEquals(AiDiagnostics.Provider.GEMINI, diagnostics.snapshot().get(0).provider());
    }

    @Test void conflictAndOutOfScopeMatchTheQwenReading() throws Exception {
        var p = parser(200, envelope("{\"decision\":\"CONFLICT\"}"));
        var conflict = p.parse("vừa nhận Đà Nẵng vừa nhận Huế cùng lúc", deadline(), List.of("Đà Nẵng", "Huế"));
        assertEquals("NEEDS_CLARIFICATION", conflict.intent()); assertEquals(List.of("conflicts"), conflict.conflicts());
        stop(); calls.set(0);
        var q = parser(200, envelope("{\"decision\":\"OUT_OF_SCOPE\"}"));
        var out = q.parse("viết giúp tôi bài thơ", deadline(), List.of());
        assertEquals("OUT_OF_SCOPE", out.intent()); assertNull(out.passengers()); assertEquals(List.of(), out.conflicts());
    }

    @Test void plainContractWithoutBranchListStillWorks() throws Exception {
        var p = parser(200, envelope(valid()));
        assertEquals(4, p.parse("4 người, ngân sách 3 triệu").passengers());
        assertFalse(json.readTree(requestBody).at("/generationConfig/responseJsonSchema").has("anyOf"));
    }

    @Test void missingKeyAnswers503WithoutAnyRequest() throws Exception {
        serve(200, envelope(valid()));
        for (String blank : Arrays.asList(null, "", "  ")) {
            var p = new GeminiCriteriaParser(json, blank, MODEL, endpoint, Duration.ofSeconds(2),
                new GeminiDailyLimit(Clock.systemUTC(), 450, 1000), capacity, diagnostics);
            assertFalse(p.configured());
            var error = assertThrows(DomainException.class, () -> p.parse("tìm xe 4 chỗ", deadline(), List.of()));
            assertEquals(503, error.status.value()); assertEquals(GeminiCriteriaParser.NOT_CONFIGURED, error.getMessage());
            assertOnlyCause(AiDiagnostics.Cause.DISABLED, blank);
        }
        assertEquals(0, calls.get());
    }

    @Test void invalidInputDoesNotCallProvider() throws Exception {
        var p = parser(200, envelope(valid()));
        for (String text : Arrays.asList(null, " ", "x".repeat(1001))) assertEquals(400, status(p, text, List.of()));
        assertEquals(0, calls.get());
    }

    @Test void googleQuotaIs429AndNeverRetried() throws Exception {
        var p = parser(429, "raw-provider-error " + KEY);
        var error = assertThrows(DomainException.class, () -> p.parse("tìm xe", deadline(), List.of()));
        assertEquals(429, error.status.value()); assertFalse(error.getMessage().contains(KEY));
        assertTrue(error.getMessage().contains("biểu mẫu"));
        assertEquals(1, calls.get()); assertOnlyCause(AiDiagnostics.Cause.QUOTA, null);
    }

    @Test void sharedDailyAndMinuteBudgetsRefuseBeforeSending() throws Exception {
        var shared = new GeminiDailyLimit(Clock.systemUTC(), 1, 1000);
        assertEquals(GeminiDailyLimit.Refusal.NONE, shared.tryAcquire(), "a chat call spends the shared slot");
        var p = parser(200, envelope(valid()), Duration.ofSeconds(2), shared);
        var daily = assertThrows(DomainException.class, () -> p.parse("tìm xe", deadline(), List.of()));
        assertEquals(429, daily.status.value()); assertTrue(daily.getMessage().contains("1 lượt Gemini hôm nay"));
        assertOnlyCause(AiDiagnostics.Cause.DAILY_LIMIT, null);
        stop();
        var minute = new GeminiDailyLimit(Clock.systemUTC(), 450, 1);
        var q = parser(200, envelope(valid()), Duration.ofSeconds(2), minute);
        q.parse("4 người, ngân sách 3 triệu", deadline(), null);
        var busy = assertThrows(DomainException.class, () -> q.parse("tìm xe", deadline(), List.of()));
        assertEquals(429, busy.status.value()); assertTrue(busy.getMessage().contains("một phút"));
        assertEquals(1, calls.get());
    }

    @Test void badEnvelopesFailClosedWith503() throws Exception {
        var cases = List.of(
            "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\",\"content\":{\"parts\":[{\"text\":\"{}\"}]}}]}",
            "{\"candidates\":[{\"finishReason\":\"SAFETY\",\"content\":{\"parts\":[{\"functionCall\":{}}]}}]}",
            "{\"promptFeedback\":{\"blockReason\":\"OTHER\"},\"candidates\":[]}",
            "{\"candidates\":[]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"{}\"},{\"text\":\"{}\"}]}}]}",
            "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"{}\",\"functionCall\":{}}]}}]}",
            "not json");
        for (String response : cases) {
            var p = parser(200, response);
            assertEquals(503, status(p, "tìm xe", List.of()), response);
            stop();
        }
    }

    @Test void contentThatBreaksTheContractIsRefused() throws Exception {
        var cases = List.of(
            "{\"decision\":\"RENTAL\",\"extraction\":" + valid().replace("\"passengers\":4", "\"passengers\":4.5") + "}",
            "{\"decision\":\"RENTAL\",\"extraction\":" + valid().replace("\"conflicts\":[]", "\"conflicts\":[],\"total\":1") + "}",
            "{\"decision\":\"CONFLICT\",\"extraction\":{}}",
            "{\"decision\":\"MAYBE\"}",
            "[]");
        for (String content : cases) {
            diagnostics = new AiDiagnostics();
            var p = parser(200, envelope(content));
            assertEquals(503, status(p, "4 người nhận Đà Nẵng", List.of("Đà Nẵng")), content);
            assertOnlyCause(AiDiagnostics.Cause.SCHEMA_INVALID, content);
            stop();
        }
    }

    @Test void redirectsAreNotFollowedAndDeadlineFailsClosed() throws Exception {
        var p = parser(302, "redirect");
        assertEquals(503, status(p, "tìm xe", List.of())); assertEquals(1, calls.get());
        stop();
        var slow = parser(200, "SLOW", Duration.ofMillis(80), new GeminiDailyLimit(Clock.systemUTC(), 450, 1000));
        long start = System.nanoTime();
        assertEquals(503, status(slow, "tìm xe", List.of()));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(2)) < 0);
    }

    @Test void configRejectsBadKeyModelOrEndpoint() {
        var daily = new GeminiDailyLimit(Clock.systemUTC(), 450, 1000);
        assertThrows(IllegalArgumentException.class, () -> new GeminiCriteriaParser(json, "bad key", MODEL, daily, capacity, diagnostics));
        assertThrows(IllegalArgumentException.class, () -> new GeminiCriteriaParser(json, KEY, "../other", daily, capacity, diagnostics));
        assertThrows(IllegalArgumentException.class, () -> new GeminiCriteriaParser(json, KEY, "qwen3:8b", daily, capacity, diagnostics));
        assertThrows(IllegalArgumentException.class, () -> new GeminiCriteriaParser(json, KEY, MODEL,
            URI.create("https://example.com/model"), Duration.ofSeconds(1), daily, capacity, diagnostics));
        assertTrue(new GeminiCriteriaParser(json, KEY, MODEL, daily, capacity, diagnostics).configured());
    }
}
