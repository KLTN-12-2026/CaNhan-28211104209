package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;
import com.carrental.exception.DomainException;
import com.carrental.modules.ai.*;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.slf4j.LoggerFactory;

class GeminiChatModelTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String KEY = "fake-key-only-RT-G1";
    static final String MODEL = "gemini-3.5-flash-lite";
    static final String ANSWER = """
        {"reply":"TRA_LOI","intent":"ANSWER","citations":["K-B04"],"criteria":null}
        """;
    static final String SEARCH = """
        {"reply":"TIM_XE","intent":"SEARCH_VEHICLES","citations":[],"criteria":{
        "pickupDate":"2026-12-10","returnDate":"2026-12-12","pickupBranchName":"Đà Nẵng",
        "returnBranchName":null,"passengers":4,"budgetVndTotal":3000000,"transmission":"AUTO","unresolvedFields":[]}}
        """;
    static final QwenChatModel.SearchHints HINTS = new QwenChatModel.SearchHints(List.of("Đà Nẵng"), "AUTO");
    HttpServer stub, qwenStub;
    ExecutorService executor;
    final AtomicReference<String> raw = new AtomicReference<>();
    final AtomicInteger status = new AtomicInteger(200), qwenCalls = new AtomicInteger();
    final AtomicLong delay = new AtomicLong();
    /** Statuses answered first, one per request, before falling back to {@link #status}. */
    final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();
    final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    final List<String> keys = new CopyOnWriteArrayList<>(), paths = new CopyOnWriteArrayList<>();
    final AiDiagnostics diagnostics = new AiDiagnostics();
    final AiProviderCapacity capacity = new AiProviderCapacity();
    GeminiChatModel model;
    URI endpoint;

    @BeforeEach void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        stub.setExecutor(executor);
        stub.createContext("/", exchange -> {
            requests.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
            keys.add(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            paths.add(exchange.getRequestURI().toString());
            try {
                Thread.sleep(delay.get());
                byte[] bytes = raw.get().getBytes(StandardCharsets.UTF_8);
                Integer next = statuses.poll();
                exchange.sendResponseHeaders(next != null ? next : status.get(), bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        stub.start();
        qwenStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        qwenStub.createContext("/", e -> { qwenCalls.incrementAndGet(); e.sendResponseHeaders(500, -1); e.close(); });
        qwenStub.start();
        endpoint = URI.create("http://127.0.0.1:" + stub.getAddress().getPort()
            + "/v1beta/models/" + MODEL + ":generateContent");
        model = create(200, Clock.systemUTC(), Duration.ofSeconds(2));
        reply(ANSWER);
    }

    @AfterEach void stop() throws Exception {
        stub.stop(0); qwenStub.stop(0); executor.shutdownNow();
        assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
    }

    GeminiChatModel create(int limit, Clock clock, Duration timeout) {
        return new GeminiChatModel(JSON, KEY, MODEL, endpoint, timeout, new GeminiDailyLimit(clock, limit, 1000), capacity, diagnostics);
    }
    static String envelope(String text) throws com.fasterxml.jackson.core.JsonProcessingException {
        return JSON.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
            "content", Map.of("role", "model", "parts", List.of(Map.of("text", text)))))));
    }
    void reply(String text) throws Exception { raw.set(envelope(text)); }
    static ChatPromptBuilder.Prompt prompt() {
        return new ChatPromptBuilder.Prompt(List.of(new ChatPromptBuilder.Message("system", "Luật cố định"),
            new ChatPromptBuilder.Message("user", "Tôi hỏi về xe"),
            new ChatPromptBuilder.Message("assistant", "Bạn cần biết gì?"),
            new ChatPromptBuilder.Message("user", "Đơn chờ xác nhận được giữ bao lâu?")), List.of("K-B04"), "v1");
    }
    QwenChatModel.Reply ask() { return model.ask(prompt(), AiRequestDeadline.start(), HINTS); }
    DomainException error(int code, String contains) {
        var error = assertThrows(DomainException.class, this::ask);
        assertEquals(code, error.status.value());
        assertTrue(error.getMessage().contains(contains), error.getMessage());
        assertFalse(error.toString().contains(KEY));
        assertNull(error.getCause(), "raw transport/provider exceptions must not escape");
        return error;
    }

    @Test void answerAndWireContract() {
        var answer = ask();
        assertEquals("ANSWER", answer.intent()); assertEquals(List.of("K-B04"), answer.citations());
        assertNull(answer.criteria()); assertEquals("gemini", model.provider()); assertEquals(MODEL, model.model());
        assertEquals(List.of(KEY), keys);
        assertEquals(List.of("/v1beta/models/" + MODEL + ":generateContent"), paths);
        assertEquals("generativelanguage.googleapis.com", GeminiChatModel.productionEndpoint(MODEL).getHost());
        assertEquals("https", GeminiChatModel.productionEndpoint(MODEL).getScheme());
        var sent = requests.getFirst();
        assertTrue(sent.path("systemInstruction").toString().contains("Luật cố định"));
        assertTrue(sent.path("systemInstruction").toString().contains("criteria"));
        assertEquals("model", sent.path("contents").get(1).path("role").asText());
        assertEquals("Bạn cần biết gì?", sent.path("contents").get(1).path("parts").get(0).path("text").asText());
        var config = sent.path("generationConfig");
        assertEquals(1, config.path("candidateCount").asInt());
        assertEquals("application/json", config.path("responseMimeType").asText());
        assertTrue(config.path("maxOutputTokens").asInt() > 0);
        assertSchemaSubset(config.path("responseSchema"));
        assertTrue(config.path("responseSchema").path("properties").path("criteria").path("nullable").asBoolean());
        assertFalse(sent.toString().contains(KEY));
    }

    @Test void textPartMayCarryThoughtSignatureButNothingElse() throws Exception {
        raw.set(JSON.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
            "content", Map.of("role", "model", "parts", List.of(Map.of("text", ANSWER, "thoughtSignature", "c2ln"))))))));
        assertEquals("ANSWER", ask().intent());
        raw.set(JSON.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
            "content", Map.of("role", "model", "parts", List.of(Map.of("text", ANSWER, "thoughtSignature", 7))))))));
        error(503, "không đúng định dạng");
        raw.set(JSON.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
            "content", Map.of("role", "model", "parts", List.of(Map.of("text", ANSWER, "functionCall", Map.of("name", "x")))))))));
        error(503, "không đúng định dạng");
    }

    static void assertSchemaSubset(JsonNode schema) {
        assertTrue(schema.path("type").isTextual());
        schema.fieldNames().forEachRemaining(k -> assertTrue(Set.of("type", "properties", "required",
            "enum", "nullable", "items", "maxItems").contains(k), k));
        schema.path("properties").elements().forEachRemaining(GeminiChatModelTest::assertSchemaSubset);
        if (schema.has("items")) assertSchemaSubset(schema.get("items"));
    }

    @Test void searchAndNullableCriteriaValuesReuseBusinessValidation() throws Exception {
        reply(SEARCH);
        var c = ask().criteria();
        assertEquals("2026-12-10", c.pickupDate()); assertEquals(4, c.passengers());
        assertEquals(3000000L, c.budgetVndTotal()); assertNull(c.returnBranchName());
        var node = JSON.readTree(SEARCH);
        for (String field : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName",
                "passengers", "budgetVndTotal", "transmission"))
            ((com.fasterxml.jackson.databind.node.ObjectNode) node.path("criteria")).putNull(field);
        reply(node.toString());
        c = ask().criteria();
        assertNull(c.pickupDate()); assertNull(c.passengers()); assertNull(c.budgetVndTotal());
        assertEquals(List.of(), c.unresolvedFields());
        reply(SEARCH.replace("2026-12-10", "2026-02-30"));
        assertNull(ask().criteria().pickupDate(), "invalid dates become missing, same as Qwen");
    }

    @ParameterizedTest @ValueSource(strings = {
        "null", "{}", "[]",
        "{\"reply\":null,\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"BAD\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"BAD\",\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"citations\":[\"K-Z99\"],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null,\"extra\":1}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"TIM_XE\",\"intent\":\"SEARCH_VEHICLES\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"CHUA_CO\",\"intent\":\"ANSWER\",\"citations\":[\"K-B04\"],\"criteria\":null}"
    })
    void rejectsWrongSchema(String response) throws Exception {
        reply(response); error(503, "không đúng định dạng");
    }

    @ParameterizedTest @ValueSource(strings = {"\"4\"", "4.2", "true", "{}", "[]"})
    void rejectsWrongNumericType(String value) throws Exception {
        reply(SEARCH.replace("\"passengers\":4", "\"passengers\":" + value));
        error(503, "không đúng định dạng");
    }

    @ParameterizedTest @ValueSource(strings = {
        "{\"candidates\":[]}",
        "{\"candidates\":[{},{}]}",
        "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"functionCall\":{}}]}}]}",
        "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"{}\",\"functionCall\":{}}]}}]}",
        "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"{}\"},{\"text\":\"{}\"}]}}]}",
        "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{}\"}]}}]}",
        "null", "invalid-json"
    })
    void rejectsEnvelope(String body) { raw.set(body); error(503, "không đúng định dạng"); }

    @ParameterizedTest @CsvSource({"400,503", "401,503", "403,503", "429,429", "500,503"})
    void httpErrorsAreExplicitAndSanitized(int providerCode, int expected) {
        status.set(providerCode); raw.set(KEY + " raw-sensitive-body");
        var log = new ListAppender<ILoggingEvent>(); log.start();
        var logger = (Logger) LoggerFactory.getLogger(AiDiagnostics.class); logger.addAppender(log);
        try {
            var failure = error(expected, String.valueOf(providerCode));
            assertEquals(1, requests.size(), "only HTTP 503 is tried again");
            assertFalse(failure.toString().contains("raw-sensitive-body"));
            assertFalse(log.list.isEmpty());
            for (var event : log.list) {
                assertFalse(event.getFormattedMessage().contains(KEY));
                assertFalse(event.getFormattedMessage().contains("raw-sensitive-body"));
            }
        } finally { logger.detachAppender(log); log.stop(); }
    }

    // RT-GEM-RETRY: Google's 503 (model overloaded) gets exactly one more request after a short pause.
    @Test void a503IsTriedOnceMoreAndTheSecondAnswerIsUsed() {
        statuses.add(503);
        long started = System.nanoTime();
        var reply = ask();
        assertEquals("ANSWER", reply.intent());
        assertEquals(List.of("K-B04"), reply.citations());
        assertEquals(2, requests.size());
        assertEquals(requests.get(0), requests.get(1), "the same request is sent again");
        assertTrue(Duration.ofNanos(System.nanoTime() - started).compareTo(GeminiChatModel.RETRY_PAUSE) >= 0, "it pauses first");
        var counts = new EnumMap<AiDiagnostics.Cause, Long>(AiDiagnostics.Cause.class);
        diagnostics.snapshot().stream().filter(e -> e.provider() == AiDiagnostics.Provider.GEMINI)
            .forEach(e -> counts.merge(e.cause(), e.count(), Long::sum));
        assertEquals(Map.of(AiDiagnostics.Cause.PROVIDER_HTTP, 1L, AiDiagnostics.Cause.SUCCESS, 1L), counts,
            "the first 503 stays visible in diagnostics");
    }

    @Test void aSecond503IsReportedAndNoThirdRequestIsSent() {
        statuses.add(503); statuses.add(503); statuses.add(200);
        error(503, "(503)");
        assertEquals(2, requests.size());
    }

    @Test void theRetryIsCountedAndARefusedSlotKeepsTheFirst503() {
        var instant = new AtomicReference<>(Instant.parse("2026-12-04T10:00:00Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(instant.get(), zone); }
            public Instant instant() { return instant.get(); }
        };
        model = new GeminiChatModel(JSON, KEY, MODEL, endpoint, Duration.ofSeconds(2),
            new GeminiDailyLimit(clock, 450, 2), capacity, diagnostics);
        statuses.add(503);
        ask();
        assertEquals(2, requests.size(), "503 then success uses two slots of the per-minute cap");
        error(429, "quá nhiều câu hỏi");
        assertEquals(2, requests.size());
        instant.set(Instant.parse("2026-12-04T10:01:00Z"));
        model = new GeminiChatModel(JSON, KEY, MODEL, endpoint, Duration.ofSeconds(2),
            new GeminiDailyLimit(clock, 1, 1000), capacity, diagnostics);
        statuses.add(503);
        error(503, "(503)");
        assertEquals(3, requests.size(), "the daily limit refuses the retry, so it is not sent");
    }

    @Test void aNearlySpentBudgetIsNotTriedAgain() {
        var tick = new AtomicLong();
        var deadline = AiRequestDeadline.withTicker(Duration.ofSeconds(60), tick::get);
        tick.set(Duration.ofSeconds(59).toNanos() + 500_000_000L);
        statuses.add(503);
        var failure = assertThrows(DomainException.class, () -> model.ask(prompt(), deadline, HINTS));
        assertEquals(503, failure.status.value());
        assertTrue(failure.getMessage().contains("(503)"), failure.getMessage());
        assertEquals(1, requests.size());
    }

    @Test void confirmsIsTriedAgainAfterA503Too() throws Exception {
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        statuses.add(503);
        assertTrue(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(2, requests.size());
        statuses.add(503); statuses.add(503);
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(4, requests.size());
    }

    @ParameterizedTest @ValueSource(strings = {"SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "OTHER"})
    void blockingReasonsAreExplicit(String reason) {
        raw.set("{\"promptFeedback\":{\"blockReason\":\"" + reason + "\"}}");
        error(503, reason);
        raw.set("{\"candidates\":[{\"finishReason\":\"" + reason + "\"}]}");
        error(503, reason);
    }

    @Test void unknownReasonNeverEchoesProviderTextAndMaxTokensIsDistinct() {
        raw.set("{\"promptFeedback\":{\"blockReason\":\"" + KEY + "\"}}");
        error(503, "không xác định");
        raw.set("{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\"}]}");
        error(503, "vượt giới hạn độ dài");
    }

    @Test void bodyBoundTimeoutAndExpiredDeadline() {
        raw.set("x".repeat(32769)); error(503, "không đúng định dạng");
        assertTrue(diagnostics.snapshot().stream().anyMatch(e -> e.cause() == AiDiagnostics.Cause.RESPONSE_TOO_LARGE));
        delay.set(250);
        model = create(200, Clock.systemUTC(), Duration.ofMillis(50));
        error(503, "quá thời gian");
        var tick = new AtomicLong();
        var deadline = AiRequestDeadline.withTicker(Duration.ofSeconds(1), tick::get);
        tick.set(Duration.ofSeconds(2).toNanos());
        int before = requests.size();
        var failure = assertThrows(DomainException.class, () -> model.ask(prompt(), deadline, HINTS));
        assertTrue(failure.getMessage().contains("quá thời gian"));
        assertEquals(before, requests.size(), "expired deadline does not dispatch");
    }

    @Test void confirmsYesNoFailureAndSensitivePayloads() throws Exception {
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        assertTrue(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertSchemaSubset(requests.getFirst().path("generationConfig").path("responseSchema"));
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"khong\"}");
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        status.set(500);
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        int count = requests.size();
        for (String pii : List.of("a@b.vn", "0901234567", "123456789012")) {
            assertFalse(model.confirms(pii, "Cọc 30%.", AiRequestDeadline.start()));
            assertFalse(model.confirms("Cọc bao nhiêu?", pii, AiRequestDeadline.start()));
        }
        assertEquals(count, requests.size());
    }

    /** RT-P1-CONFIRM3: a valid "khong" is REJECTED; a provider that gives no usable verdict is UNAVAILABLE with the cause. */
    @Test void confirmationTellsAValidNoFromAProviderFailure() throws Exception {
        var deadline = AiRequestDeadline.start();
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        assertEquals(Confirmation.CONFIRMED, model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", deadline));
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"khong\"}");
        assertEquals(Confirmation.REJECTED, model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        status.set(500);
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.PROVIDER_HTTP),
            model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        status.set(429);
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.QUOTA),
            model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        status.set(200);
        statuses.add(503); statuses.add(503);
        var overloaded = model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start());
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.PROVIDER_HTTP), overloaded, "503 after the one retry");
        assertEquals("UNAVAILABLE:PROVIDER_HTTP", overloaded.label());
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co thể\"}");
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID),
            model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()), "a verdict of the wrong shape is no verdict");
        raw.set("{\"candidates\":[]}");
        // Same cause the diagnostics already record for an envelope of the wrong shape (invalid() is SCHEMA_INVALID).
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID),
            model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        // Personal data is never sent: a deliberate refusal, not a provider failure.
        int count = requests.size();
        assertEquals(Confirmation.REJECTED, model.confirmation("Gọi 0901234567 nhé", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(count, requests.size());
        // The boolean view is unchanged: only CONFIRMED is true.
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"khong\"}");
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
    }

    @Test void anInterruptedSecondLookIsUnavailableAndKeepsTheInterruptFlag() throws Exception {
        // Interrupted while waiting to retry a 503: no verdict, and the interrupt is not swallowed.
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        statuses.add(503);
        int before = requests.size();
        var caller = Thread.currentThread();
        // Interrupt only once the 503 has been answered and the caller is parked in the retry pause.
        var interrupter = new Thread(() -> {
            long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (System.nanoTime() < until && !(requests.size() > before
                    && caller.getState() == Thread.State.TIMED_WAITING
                    && java.util.Arrays.stream(caller.getStackTrace()).anyMatch(f -> f.getMethodName().equals("sleep")))) {
                Thread.onSpinWait();
            }
            caller.interrupt();
        });
        interrupter.start();
        boolean interrupted;
        try {
            assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.INTERRUPTED),
                model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        } finally {
            interrupted = Thread.interrupted(); // clear before join so join cannot throw
            interrupter.join();
        }
        assertTrue(interrupted, "the interrupt is not swallowed");
        assertEquals(before + 1, requests.size(), "interrupted in the pause: no second request");
    }

    @Test void confirmationWithoutAKeyOrPastTheDailyLimitIsUnavailable() throws Exception {
        var keyless = new GeminiChatModel(JSON, "", MODEL, endpoint, Duration.ofSeconds(2),
            new GeminiDailyLimit(Clock.systemUTC(), 200, 1000), capacity, diagnostics);
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.DISABLED),
            keyless.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(0, requests.size());
        var limited = create(1, Clock.systemUTC(), Duration.ofSeconds(2));
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        assertEquals(Confirmation.CONFIRMED, limited.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.DAILY_LIMIT),
            limited.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(1, requests.size(), "the refused call is not sent");
    }

    @Test void request201IsNotSentAndFailuresAndConfirmsCount() throws Exception {
        for (int i = 0; i < 198; i++) ask();
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        assertTrue(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        status.set(500); error(503, "500");
        error(429, "Trợ lý AI đã dùng hết 200 lượt Gemini hôm nay; bạn vẫn có thể tìm xe ở trang Tìm xe.");
        assertEquals(200, requests.size());
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(200, requests.size());
    }

    @Test void pacificMidnightResetsCounterNotUtcMidnight() {
        var instant = new AtomicReference<>(Instant.parse("2026-12-03T23:59:59Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(instant.get(), zone); }
            public Instant instant() { return instant.get(); }
        };
        model = create(1, clock, Duration.ofSeconds(2));
        ask();
        instant.set(Instant.parse("2026-12-04T00:00:00Z")); error(429, "1 lượt");
        instant.set(Instant.parse("2026-12-04T07:59:59Z")); error(429, "1 lượt");
        instant.set(Instant.parse("2026-12-04T08:00:00Z")); ask();
        assertEquals(2, requests.size());
    }

    @Test void perMinuteCapRefusesBeforeSendingAndFreesAfterSixtySeconds() throws Exception {
        // G1: the free tier allows 15 requests/minute; KDrive stops itself before Google answers 429.
        var instant = new AtomicReference<>(Instant.parse("2026-12-03T10:00:00Z"));
        Clock clock = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(instant.get(), zone); }
            public Instant instant() { return instant.get(); }
        };
        model = new GeminiChatModel(JSON, KEY, MODEL, endpoint, Duration.ofSeconds(2),
            new GeminiDailyLimit(clock, 450, 2), capacity, diagnostics);
        ask();
        instant.set(Instant.parse("2026-12-03T10:00:30Z")); ask();
        instant.set(Instant.parse("2026-12-03T10:00:59Z"));
        error(429, "Trợ lý AI đang nhận quá nhiều câu hỏi; vui lòng thử lại sau khoảng một phút.");
        assertEquals(2, requests.size(), "the refused call is not sent");
        reply("{\"y_chinh\":\"cọc\",\"kq\":\"co\"}");
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()), "confirms shares the cap");
        instant.set(Instant.parse("2026-12-03T10:01:00Z"));
        assertTrue(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()), "the first slot is free again");
        assertEquals(3, requests.size());
    }

    @Test void selectorUsesGeminiEvenWithQwenPresentAndNeverFallsBack() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("gemini", model);
        var qwen = new QwenChatModel(JSON, URI.create("http://127.0.0.1:" + qwenStub.getAddress().getPort() + "/api/chat"),
            Duration.ofSeconds(1), "qwen3:4b", capacity, diagnostics);
        beans.addBean("qwen", qwen);
        var config = new ChatModelConfiguration();
        ChatModel selected = config.selectedChatModel("gemini", beans.getBeanProvider(QwenChatModel.class),
            beans.getBeanProvider(GeminiChatModel.class));
        assertSame(model, selected);
        selected.ask(prompt(), AiRequestDeadline.start(), HINTS);
        for (int code : List.of(400, 401, 403, 429, 500)) {
            status.set(code);
            assertThrows(DomainException.class, () -> selected.ask(prompt(), AiRequestDeadline.start(), HINTS));
            assertFalse(selected.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        }
        assertEquals(0, qwenCalls.get());
        assertSame(qwen, config.selectedChatModel("qwen", beans.getBeanProvider(QwenChatModel.class),
            beans.getBeanProvider(GeminiChatModel.class)));
        assertThrows(IllegalArgumentException.class, () -> config.selectedChatModel("typo",
            beans.getBeanProvider(QwenChatModel.class), beans.getBeanProvider(GeminiChatModel.class)));
    }

    @Test void missingKeyStartsButEveryCallIs503WithoutHttpAndModelHostAreRestricted() {
        // G1: Gemini is the default chat model, so a missing key must not stop the whole application.
        new ApplicationContextRunner().withUserConfiguration(ChatModelConfiguration.class, GeminiChatModel.class)
            .withBean(ObjectMapper.class, () -> JSON).withBean(AiProviderCapacity.class).withBean(AiDiagnostics.class)
            .withBean(GeminiDailyLimit.class, () -> new GeminiDailyLimit(Clock.systemUTC(), 450))
            .withPropertyValues("app.ai-chat-provider=gemini", "GEMINI_API_KEY=")
            .run(context -> {
                assertNull(context.getStartupFailure());
                var selected = (GeminiChatModel) context.getBean("selectedChatModel");
                assertFalse(selected.configured());
                var error = assertThrows(DomainException.class, () -> selected.ask(prompt(), AiRequestDeadline.start(), HINTS));
                assertEquals(503, error.status.value());
                assertEquals(GeminiChatModel.NOT_CONFIGURED, error.getMessage());
                assertFalse(selected.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
            });
        var blank = new GeminiChatModel(JSON, " ", MODEL, endpoint, Duration.ofSeconds(1),
            new GeminiDailyLimit(Clock.systemUTC(), 1), capacity, diagnostics);
        assertFalse(blank.configured());
        assertEquals(503, assertThrows(DomainException.class,
            () -> blank.ask(prompt(), AiRequestDeadline.start(), HINTS)).status.value());
        assertEquals(0, requests.size(), "an unconfigured model sends nothing");
        assertTrue(model.configured());
        assertThrows(IllegalArgumentException.class, () -> new GeminiChatModel(JSON, "bad key", MODEL, endpoint,
            Duration.ofSeconds(1), new GeminiDailyLimit(Clock.systemUTC(), 1), capacity, diagnostics),
            "a malformed key is still refused at startup");
        for (String value : List.of("../secret", "gemini-x?key=secret", "qwen3:4b", "gemini-" + "a".repeat(81)))
            assertThrows(IllegalArgumentException.class, () -> GeminiChatModel.productionEndpoint(value));
        assertThrows(IllegalArgumentException.class, () -> new GeminiChatModel(JSON, KEY, MODEL,
            URI.create("https://example.test/"), Duration.ofSeconds(1), new GeminiDailyLimit(Clock.systemUTC(), 200), capacity, diagnostics));
    }
}
