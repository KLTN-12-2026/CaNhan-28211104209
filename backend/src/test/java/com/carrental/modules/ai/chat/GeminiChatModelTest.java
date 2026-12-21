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
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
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
    static final ChatContract.SearchHints HINTS = new ChatContract.SearchHints(List.of("Đà Nẵng"), "AUTO");
    HttpServer stub;
    ExecutorService executor;
    final AtomicReference<String> raw = new AtomicReference<>();
    final AtomicInteger status = new AtomicInteger(200);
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
        endpoint = URI.create("http://127.0.0.1:" + stub.getAddress().getPort()
            + "/v1beta/models/" + MODEL + ":generateContent");
        model = create(200, Clock.systemUTC(), Duration.ofSeconds(2));
        reply(ANSWER);
    }

    @AfterEach void stop() throws Exception {
        stub.stop(0); executor.shutdownNow();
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
    ChatContract.Reply ask() { return model.ask(prompt(), AiRequestDeadline.start(), HINTS); }
    DomainException error(int code, String contains) {
        var error = assertThrows(DomainException.class, this::ask);
        assertEquals(code, error.status.value());
        assertTrue(error.getMessage().contains(contains), error.getMessage());
        assertFalse(error.toString().contains(KEY));
        assertNull(error.getCause(), "raw transport/provider exceptions must not escape");
        return error;
    }

    @Test void providerStatusDistinguishesSuccessfulHttpFromNoResponse() throws Exception {
        raw.set("invalid-json");
        var malformed = assertThrows(GeminiChatModel.CallFailure.class, this::ask);
        assertEquals(200, malformed.providerStatus);
        assertEquals(AiDiagnostics.Cause.ENVELOPE_INVALID, malformed.cause);
        reply("{}");
        var schema = assertThrows(GeminiChatModel.CallFailure.class, this::ask);
        assertEquals(200, schema.providerStatus);
        assertEquals(AiDiagnostics.Cause.SCHEMA_INVALID, schema.cause);
        var unavailable = new GeminiChatModel(JSON, "", MODEL, endpoint, Duration.ofSeconds(2),
            new GeminiDailyLimit(Clock.systemUTC(), 100, 100), capacity, diagnostics);
        var disabled = assertThrows(GeminiChatModel.CallFailure.class,
            () -> unavailable.ask(prompt(), AiRequestDeadline.start(), HINTS));
        assertEquals(0, disabled.providerStatus);
        delay.set(1000);
        model = create(100, Clock.systemUTC(), Duration.ofMillis(100));
        var timeout = assertThrows(GeminiChatModel.CallFailure.class, this::ask);
        assertEquals(0, timeout.providerStatus);
        assertEquals(AiDiagnostics.Cause.PROVIDER_TIMEOUT, timeout.cause);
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
        assertNull(ask().criteria().pickupDate(), "invalid dates become missing (ChatContract)");
    }

    // P8-MODEL: the quality wishes ride in the same answer; only approved tag names are kept, a tag in both lists is
    // dropped from both, a wrong type is the wrong schema, and a draft without the keys is read as before.
    @Test void qualityWishesAreReadFromTheSameAnswer() throws Exception {
        var schema = GeminiChatModel.schema(List.of("K-B04"), HINTS);
        var criteria = JSON.valueToTree(schema).path("properties").path("criteria").path("properties");
        assertEquals(JSON.valueToTree(ChatQualityWishes.TAGS), criteria.path("qualityWanted").path("items").path("enum"));
        assertEquals(JSON.valueToTree(ChatQualityWishes.TAGS), criteria.path("qualityDeclined").path("items").path("enum"));
        assertEquals("BOOLEAN", criteria.path("qualityOther").path("type").asText());
        assertSchemaSubset(JSON.valueToTree(schema));

        String with = "\"unresolvedFields\":[],\"qualityWanted\":%s,\"qualityDeclined\":%s,\"qualityOther\":%s}}";
        reply(SEARCH.replace("\"unresolvedFields\":[]}}", with.formatted("[\"Cốp rộng\",\"Hack\"]", "[\"Ghế êm, rộng\"]", "true")));
        var q = ask().criteria().quality();
        assertEquals(List.of("Cốp rộng"), q.wanted(), "a name outside the approved tags is dropped");
        assertEquals(List.of("Ghế êm, rộng"), q.declined());
        assertTrue(q.other());
        reply(SEARCH.replace("\"unresolvedFields\":[]}}", with.formatted("[\"Cốp rộng\"]", "[\"Cốp rộng\"]", "false")));
        q = ask().criteria().quality();
        assertEquals(List.of(), q.wanted(), "wanted and declined at once decides nothing");
        assertEquals(List.of(), q.declined());
        assertEquals(List.of("Cốp rộng"), q.unsure(), "left to the backend's rules");
        reply(SEARCH);
        assertNull(ask().criteria().quality(), "without the keys the rules decide");
        reply(SEARCH.replace("\"unresolvedFields\":[]}}", with.formatted("[]", "[]", "\"yes\"")));
        error(503, "không đúng định dạng");
        reply(SEARCH.replace("\"unresolvedFields\":[]}}", with.formatted("[1]", "[]", "false")));
        error(503, "không đúng định dạng");
        reply(SEARCH.replace("\"unresolvedFields\":[]}}", "\"unresolvedFields\":[],\"qualityWanted\":[]}}"));
        error(503, "không đúng định dạng");
    }

    // P8-CITE: a source the model invents is handed to ChatService, which drops it (UNKNOWN_CITATION) and answers
    // from approved text; before, the whole answer was refused and the customer saw an error.
    @Test void anInventedCitationIsPassedOnForTheServiceToDrop() throws Exception {
        for (String id : List.of("K-Z99", "A3", "1")) {
            reply("{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"citations\":[\"" + id + "\"],\"criteria\":null}");
            var answer = ask();
            assertEquals("ANSWER", answer.intent());
            assertEquals(List.of(id), answer.citations());
        }
        reply("{\"reply\":\"CHUA_CO\",\"intent\":\"ANSWER\",\"citations\":[\"A3\"],\"criteria\":null}");
        var none = ask();
        assertEquals(List.of(), none.citations(), "a source on the backend's own \"no information\" reply is dropped");
        assertEquals("CHUA_CO", none.reply());
    }

    @ParameterizedTest @ValueSource(strings = {
        "null", "{}", "[]",
        "{\"reply\":null,\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"BAD\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"BAD\",\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"citations\":[\"K-B04\",\"K-B04\",\"K-B04\"],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"citations\":[4],\"criteria\":null}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null,\"extra\":1}",
        "{\"reply\":\"TRA_LOI\",\"intent\":\"ANSWER\",\"intent\":\"ANSWER\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"TIM_XE\",\"intent\":\"SEARCH_VEHICLES\",\"citations\":[],\"criteria\":null}",
        "{\"reply\":\"CHUA_CO\",\"intent\":\"ANSWER\",\"citations\":[\"K-B04\",4],\"criteria\":null}"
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
            assertEquals(providerCode, assertInstanceOf(GeminiChatModel.CallFailure.class, failure).providerStatus);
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

    // DEMO-H3: a second 503 gets one more request after a longer pause; the third answer is used.
    @Test void aSecond503IsTriedAgainAfterALongerPauseAndTheThirdAnswerIsUsed() {
        statuses.add(503); statuses.add(503);
        long started = System.nanoTime();
        var reply = ask();
        assertEquals("ANSWER", reply.intent());
        assertEquals(3, requests.size());
        assertEquals(requests.get(0), requests.get(2), "the same request is sent again");
        var waited = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(waited.compareTo(GeminiChatModel.RETRY_PAUSES.get(0).plus(GeminiChatModel.RETRY_PAUSES.get(1))) >= 0,
            "both pauses are taken: " + waited);
    }

    @Test void aThird503IsReportedAsOverloadAndNoFourthRequestIsSent() {
        statuses.add(503); statuses.add(503); statuses.add(503); statuses.add(200);
        var failure = error(503, "(503)");
        assertEquals(GeminiChatModel.OVERLOADED, failure.getMessage());
        assertEquals(503, assertInstanceOf(GeminiChatModel.CallFailure.class, failure).providerStatus);
        assertTrue(failure.getMessage().contains("chưa bị tính lượt"), "the customer learns the question was not counted");
        assertEquals(3, requests.size());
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

    long connectFailures() {
        return diagnostics.snapshot().stream().filter(e -> e.provider() == AiDiagnostics.Provider.GEMINI
            && e.cause() == AiDiagnostics.Cause.CONNECT).mapToLong(AiDiagnostics.Event::count).sum();
    }

    // DEMO-H3b: a connection that was never made is opened once more; nothing reached the provider either time.
    @Test void aRefusedConnectionIsOpenedOnceMoreThenReported() {
        model = create(200, Clock.systemUTC(), Duration.ofSeconds(10)); // a refused loopback connect can take ~2 s on Windows
        stub.stop(0);
        var failure = assertThrows(DomainException.class, this::ask);
        assertEquals(503, failure.status.value());
        assertTrue(failure.getMessage().contains("quá thời gian"), failure.getMessage());
        assertEquals(2, connectFailures(), "the refused attempt and the one retry are both recorded");
        assertEquals(0, requests.size());
        assertTrue(GeminiChatModel.CONNECT_TIMEOUT.compareTo(Duration.ofSeconds(5)) >= 0, "first connections get 5 s");
    }

    @Test void aRefusedConnectionIsNotRetriedWithoutBudget() {
        stub.stop(0);
        var tick = new AtomicLong();
        var deadline = AiRequestDeadline.withTicker(Duration.ofSeconds(60), tick::get);
        tick.set(Duration.ofSeconds(59).toNanos() + 600_000_000L);
        assertThrows(DomainException.class, () -> model.ask(prompt(), deadline, HINTS));
        assertEquals(1, diagnostics.snapshot().stream().filter(e -> e.provider() == AiDiagnostics.Provider.GEMINI)
            .mapToLong(AiDiagnostics.Event::count).sum(), "one attempt, no retry record");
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
        statuses.add(503); statuses.add(503); statuses.add(503);
        assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        assertEquals(5, requests.size(), "three overloaded answers: the first try and two retries");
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
        raw.set("x".repeat(32769));
        assertEquals(200, assertInstanceOf(GeminiChatModel.CallFailure.class,
            error(503, "không đúng định dạng")).providerStatus);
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
        statuses.add(503); statuses.add(503); statuses.add(503);
        var overloaded = model.confirmation("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start());
        assertEquals(Confirmation.unavailable(AiDiagnostics.Cause.PROVIDER_HTTP), overloaded, "503 after both retries");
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

    @Test void providerErrorsAreNeverAnsweredByAnotherModel() {
        model.ask(prompt(), AiRequestDeadline.start(), HINTS);
        for (int code : List.of(400, 401, 403, 429, 500)) {
            status.set(code);
            assertThrows(DomainException.class, () -> model.ask(prompt(), AiRequestDeadline.start(), HINTS));
            assertFalse(model.confirms("Cọc bao nhiêu?", "Cọc 30%.", AiRequestDeadline.start()));
        }
        assertThrows(IllegalArgumentException.class, () -> new ChatModelConfiguration("typo"));
        assertThrows(IllegalArgumentException.class, () -> new ChatModelConfiguration("qwen"), "RM-QWEN: no local provider");
    }

    @Test void missingKeyStartsButEveryCallIs503WithoutHttpAndModelHostAreRestricted() {
        // G1: Gemini is the default chat model, so a missing key must not stop the whole application.
        new ApplicationContextRunner().withUserConfiguration(ChatModelConfiguration.class, GeminiChatModel.class)
            .withBean(ObjectMapper.class, () -> JSON).withBean(AiProviderCapacity.class).withBean(AiDiagnostics.class)
            .withBean(GeminiDailyLimit.class, () -> new GeminiDailyLimit(Clock.systemUTC(), 450))
            .withPropertyValues("app.ai-chat-provider=gemini", "GEMINI_API_KEY=")
            .run(context -> {
                assertNull(context.getStartupFailure());
                var selected = context.getBean(GeminiChatModel.class);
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
