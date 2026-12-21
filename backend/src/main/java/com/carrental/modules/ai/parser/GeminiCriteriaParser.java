package com.carrental.modules.ai.parser;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * G2 (RT-GEM-PARSER): criteria reader. Prompt, schema and content checks are
 * {@link CriteriaExtractionContract}; Gemini transport, the shared Gemini budget and no provider fallback.
 * A missing key does not stop startup: every call answers 503 until GEMINI_API_KEY is set.
 */
@Component
@ConditionalOnProperty(name = "app.ai-criteria-provider", havingValue = "gemini", matchIfMissing = true)
public class GeminiCriteriaParser implements CriteriaParser {
    static final String NOT_CONFIGURED = "Chưa cấu hình khóa Gemini để đọc nhu cầu; hãy dùng biểu mẫu.";
    private final ObjectMapper json;
    private final String key, model;
    private final URI endpoint;
    private final Duration timeout;
    private final GeminiDailyLimit daily;
    private final AiProviderCapacity capacity;
    private final AiDiagnostics diagnostics;
    // DEMO-H3b: same 5 s as the chat; the first connection to Google after start-up can exceed 2 s.
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    public GeminiCriteriaParser(ObjectMapper mapper, @Value("${app.gemini-api-key:${GEMINI_API_KEY:}}") String key,
                                @Value("${app.gemini-chat-model:gemini-3.5-flash-lite}") String model,
                                GeminiDailyLimit daily, AiProviderCapacity capacity, AiDiagnostics diagnostics) {
        this(mapper, key, model, productionEndpoint(model), Duration.ofSeconds(30), daily, capacity, diagnostics);
    }

    /** Package-private injection point for loopback HTTP tests only; not a runtime property. */
    GeminiCriteriaParser(ObjectMapper mapper, String key, String model, URI endpoint, Duration timeout,
                         GeminiDailyLimit daily, AiProviderCapacity capacity, AiDiagnostics diagnostics) {
        safeModel(model);
        if (key == null || key.isBlank()) key = null;
        else if (key.length() > 512 || key.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)))
            throw new IllegalArgumentException("Cấu hình khóa Gemini chưa hợp lệ.");
        if (!endpoint.equals(productionEndpoint(model)) && !("http".equals(endpoint.getScheme())
                && "127.0.0.1".equals(endpoint.getHost()) && endpoint.getUserInfo() == null
                && endpoint.getQuery() == null && endpoint.getFragment() == null))
            throw new IllegalArgumentException("Endpoint Gemini không hợp lệ.");
        this.json = mapper.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        this.key = key; this.model = model; this.endpoint = endpoint; this.timeout = timeout;
        this.daily = daily; this.capacity = capacity; this.diagnostics = diagnostics;
    }

    static URI productionEndpoint(String model) {
        return URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + safeModel(model) + ":generateContent");
    }

    private static String safeModel(String model) {
        if (model == null || !model.matches("gemini-[a-z0-9.-]{1,80}"))
            throw new IllegalArgumentException("Cần chọn model Gemini hợp lệ.");
        return model;
    }

    public boolean configured() { return key != null; }

    @Override public Extraction parse(String text) {
        return parse(text, AiRequestDeadline.start(AiRequestDeadline.Operation.CRITERIA_EXTRACTION), null);
    }

    @Override public Extraction parse(String text, AiRequestDeadline deadline) { return parse(text, deadline, null); }

    @Override public Extraction parse(String text, AiRequestDeadline deadline, List<String> branchNames) {
        if (text == null || text.isBlank() || text.length() > 1000) throw DomainException.bad("Nhập nhu cầu từ 1 đến 1000 ký tự.");
        AiDiagnostics.Cause cause = AiDiagnostics.Cause.UNKNOWN;
        var stage = new CriteriaExtractionContract.Stage();
        try {
            if (key == null) {
                cause = AiDiagnostics.Cause.DISABLED;
                throw new DomainException(HttpStatus.SERVICE_UNAVAILABLE, NOT_CONFIGURED);
            }
            deadline.requireRemaining();
            try (var permit = capacity.acquire(AiProviderCapacity.Provider.GEMINI)) {
                var body = Map.of(
                    "systemInstruction", Map.of("parts", List.of(Map.of("text", CriteriaExtractionContract.prompt(branchNames)))),
                    "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", text)))),
                    "generationConfig", Map.of("responseMimeType", "application/json",
                        "responseJsonSchema", CriteriaExtractionContract.forGemini(CriteriaExtractionContract.schema(text, branchNames)),
                        "candidateCount", 1, "temperature", 0.1, "maxOutputTokens", 1024));
                var request = HttpRequest.newBuilder(endpoint).timeout(deadline.timeoutFor(timeout))
                    .header("Content-Type", "application/json").header("x-goog-api-key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
                deadline.requireRemaining();
                switch (daily.tryAcquire()) {
                    case DAILY -> { cause = AiDiagnostics.Cause.DAILY_LIMIT; throw new DomainException(HttpStatus.TOO_MANY_REQUESTS,
                        "Trợ lý AI đã dùng hết " + daily.limit() + " lượt Gemini hôm nay; hãy dùng biểu mẫu."); }
                    case MINUTE -> { cause = AiDiagnostics.Cause.CAPACITY; throw new DomainException(HttpStatus.TOO_MANY_REQUESTS,
                        "Trợ lý AI đang nhận quá nhiều yêu cầu; vui lòng thử lại sau khoảng một phút hoặc dùng biểu mẫu."); }
                    case NONE -> { }
                }
                var response = LocalHttp.send(client, request, timeout, 32768, deadline);
                if (response.status() == 429) { cause = AiDiagnostics.Cause.QUOTA; throw new DomainException(HttpStatus.TOO_MANY_REQUESTS,
                    "Gemini báo hết hạn mức (HTTP 429); hãy dùng biểu mẫu."); }
                if (response.status() != 200) { cause = AiDiagnostics.Cause.PROVIDER_HTTP; throw unavailable(); }
                cause = AiDiagnostics.Cause.ENVELOPE_INVALID;
                JsonNode envelope = json.readTree(response.body());
                if (envelope == null || !envelope.isObject()) throw unavailable();
                var block = envelope.path("promptFeedback").path("blockReason");
                if (!block.isMissingNode() && !block.isNull()) { cause = AiDiagnostics.Cause.PROVIDER_BLOCKED; throw unavailable(); }
                var candidates = envelope.path("candidates");
                if (!candidates.isArray() || candidates.size() != 1) throw unavailable();
                var candidate = candidates.get(0);
                if (!"STOP".equals(candidate.path("finishReason").asText())) {
                    if (!candidate.path("finishReason").asText().isBlank()) cause = AiDiagnostics.Cause.PROVIDER_BLOCKED;
                    throw unavailable();
                }
                var parts = candidate.path("content").path("parts");
                if (!parts.isArray() || parts.size() != 1 || !textPart(parts.get(0))) throw unavailable();
                String content = parts.get(0).path("text").textValue();
                if (content.length() > 4096) throw unavailable();
                cause = AiDiagnostics.Cause.SCHEMA_INVALID;
                var result = CriteriaExtractionContract.read(json, content, branchNames, deadline, stage);
                cause = AiDiagnostics.Cause.SUCCESS;
                return result;
            }
        } catch (DomainException error) {
            throw error;
        } catch (AiProviderCapacity.CapacityExceededException error) {
            cause = AiDiagnostics.Cause.CAPACITY;
            throw new DomainException(HttpStatus.TOO_MANY_REQUESTS, "Trợ lý đang xử lý yêu cầu khác; vui lòng thử lại.");
        } catch (InterruptedException error) {
            cause = AiDiagnostics.Cause.INTERRUPTED;
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (Exception error) {
            var transport = AiDiagnostics.transportCause(error);
            if (transport != AiDiagnostics.Cause.UNKNOWN) cause = transport;
            throw unavailable();
        } finally {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, model, cause,
                stage.stage, stage.field, deadline.elapsedNanos());
        }
    }

    /** One text part; Gemini 3.x may add an opaque thoughtSignature string, anything else is refused. */
    private static boolean textPart(JsonNode part) {
        if (part == null || !part.isObject() || !part.path("text").isTextual()) return false;
        var names = new HashSet<String>();
        part.fieldNames().forEachRemaining(names::add);
        names.remove("text");
        if (names.remove("thoughtSignature") && !part.path("thoughtSignature").isTextual()) return false;
        return names.isEmpty();
    }

    private static DomainException unavailable() {
        return new DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa đọc được nhu cầu bằng Gemini; hãy dùng biểu mẫu.");
    }
}
