package com.carrental.modules.ai.chat;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Default chat adapter (G1 RT-GEM-CHAT). No provider fallback or configurable production host. The only retries are
 * up to two more requests after Google answers HTTP 503 (RT-GEM-RETRY, DEMO-H3), within the same limits and budget.
 * A missing key does not stop the application: every call answers 503 until GEMINI_API_KEY is set.
 */
@Component
@ConditionalOnProperty(name = "app.ai-chat-provider", havingValue = "gemini", matchIfMissing = true)
public class GeminiChatModel implements ChatModel {
    static final String FLAT_RULES = """
        Luôn trả một object gồm reply, intent, citations, criteria.
        Với ANSWER hoặc OUT_OF_SCOPE, criteria là null.
        Với SEARCH_VEHICLES hoặc ASK_MISSING, citations là [] và criteria là object đủ các trường.
        """;
    private final ObjectMapper json;
    private final String key, model;
    private final URI endpoint;
    private final Duration timeout;
    private final GeminiDailyLimit daily;
    private final AiProviderCapacity capacity;
    private final AiDiagnostics diagnostics;
    static final Duration RETRY_PAUSE = Duration.ofSeconds(1);
    /** DEMO-H3: pauses before the retries after a 503; the second waits longer for a briefly overloaded model. */
    static final List<Duration> RETRY_PAUSES = List.of(RETRY_PAUSE, Duration.ofSeconds(2));
    static final String OVERLOADED = "Trợ lý AI (Gemini) đang quá tải tạm thời (503); câu hỏi này chưa bị tính lượt, "
        + "bạn vui lòng gửi lại sau ít giây.";
    static final String NOT_CONFIGURED = "Trợ lý AI chưa được cấu hình khóa Gemini; bạn vẫn có thể tìm xe ở trang Tìm xe.";
    /**
     * DEMO-H3b: the first connection to Google after start-up (DNS, TCP) took longer than the old 2 s on the demo
     * network (chat-v8 05/12: 6 CONNECT failures, all on the first calls). A connection that was never made sent no
     * request, so it is opened once more after a short pause, without another daily or per-minute slot.
     */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration CONNECT_RETRY_PAUSE = Duration.ofMillis(500);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NEVER).build();

    @Autowired
    public GeminiChatModel(ObjectMapper mapper, @Value("${app.gemini-api-key:${GEMINI_API_KEY:}}") String key,
                           @Value("${app.gemini-chat-model:gemini-3.5-flash-lite}") String model,
                           GeminiDailyLimit daily, AiProviderCapacity capacity, AiDiagnostics diagnostics) {
        this(mapper, key, model, productionEndpoint(model), Duration.ofSeconds(30), daily, capacity, diagnostics);
    }

    /** Package-private injection point for loopback HTTP tests only; not a runtime property. */
    GeminiChatModel(ObjectMapper mapper, String key, String model, URI endpoint, Duration timeout,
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
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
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

    public String provider() { return "gemini"; }
    /** False when GEMINI_API_KEY is empty; such a model refuses every call with 503. */
    public boolean configured() { return key != null; }
    public String model() { return model; }
    public String additionalInstructionRules() { return FLAT_RULES + ChatContract.CONFIRM_RULES; }

    public void checkHistory(List<ChatPromptBuilder.Turn> history) {
        if (history != null && history.stream().anyMatch(t -> t != null && SensitiveText.contains(t.text())))
            throw DomainException.bad("Vui lòng bỏ email, số điện thoại hoặc số giấy tờ khỏi lịch sử trò chuyện.");
    }

    public ChatContract.Reply ask(ChatPromptBuilder.Prompt prompt, AiRequestDeadline deadline,
                                    ChatContract.SearchHints hints) {
        var system = new StringBuilder(ChatContract.FORMAT_RULES).append(FLAT_RULES);
        var contents = new ArrayList<Map<String, Object>>();
        for (var message : prompt.messages()) {
            if ("system".equals(message.role())) system.append(message.content());
            else {
                if (SensitiveText.contains(message.content()))
                    throw DomainException.bad("Vui lòng bỏ email, số điện thoại hoặc số giấy tờ khỏi câu hỏi.");
                contents.add(content("assistant".equals(message.role()) ? "model" : "user", message.content()));
            }
        }
        system.append(ChatContract.branchLine(hints));
        return call(system.toString(), contents, schema(prompt.passageIds(), hints), deadline,
            node -> validate(node, prompt.passageIds(), hints));
    }

    public boolean confirms(String question, String answer, AiRequestDeadline deadline) {
        return confirmation(question, answer, deadline).confirmed();
    }

    /**
     * RT-P1-CONFIRM3: "co" confirms, a valid "khong" rejects; a provider that gives no usable verdict (HTTP error, 429,
     * limit, timeout, capacity, missing key, wrong shape) is UNAVAILABLE with the cause. Personal data is never sent.
     */
    @Override
    public Confirmation confirmation(String question, String answer, AiRequestDeadline deadline) {
        if (SensitiveText.contains(question) || SensitiveText.contains(answer)) return Confirmation.REJECTED;
        try {
            var properties = Map.of("y_chinh", Map.of("type", "STRING"),
                "kq", Map.of("type", "STRING", "enum", List.of("co", "khong")));
            return call(ChatContract.CONFIRM_RULES,
                List.of(content("user", "KHÁCH HỎI: " + question + "\nCÂU TRẢ LỜI: " + answer)),
                object(properties), deadline, node -> {
                    if (!fields(node, Set.of("y_chinh", "kq")) || !node.path("y_chinh").isTextual()
                        || node.path("y_chinh").textValue().length() > 60
                        || !Set.of("co", "khong").contains(node.path("kq").asText())) throw invalid();
                    return "co".equals(node.path("kq").textValue()) ? Confirmation.CONFIRMED : Confirmation.REJECTED;
                });
        } catch (CallFailure error) {
            return Confirmation.unavailable(error.cause);
        } catch (DomainException error) {
            return Confirmation.unavailable(AiDiagnostics.Cause.UNKNOWN);
        }
    }

    private static Map<String, Object> content(String role, String text) {
        return Map.of("role", role, "parts", List.of(Map.of("text", text)));
    }

    private <T> T call(String system, List<Map<String, Object>> contents, Map<String, Object> schema,
                       AiRequestDeadline deadline, Function<JsonNode, T> validator) {
        AiDiagnostics.Cause cause = AiDiagnostics.Cause.UNKNOWN;
        var providerStatus = new java.util.concurrent.atomic.AtomicInteger();
        try {
            if (key == null) throw failure(HttpStatus.SERVICE_UNAVAILABLE, AiDiagnostics.Cause.DISABLED, NOT_CONFIGURED);
            deadline.requireRemaining();
            try (var permit = capacity.acquire(AiProviderCapacity.Provider.GEMINI)) {
                var body = Map.of("systemInstruction", Map.of("parts", List.of(Map.of("text", system))),
                    "contents", contents, "generationConfig", Map.of("responseMimeType", "application/json",
                        "responseSchema", schema, "candidateCount", 1, "temperature", 0.1, "maxOutputTokens", 2048));
                String payload = json.writeValueAsString(body);
                deadline.requireRemaining();
                switch (daily.tryAcquire()) {
                    case DAILY -> throw failure(HttpStatus.TOO_MANY_REQUESTS, AiDiagnostics.Cause.DAILY_LIMIT,
                        "Trợ lý AI đã dùng hết " + daily.limit() + " lượt Gemini hôm nay; bạn vẫn có thể tìm xe ở trang Tìm xe.");
                    case MINUTE -> throw failure(HttpStatus.TOO_MANY_REQUESTS, AiDiagnostics.Cause.CAPACITY,
                        "Trợ lý AI đang nhận quá nhiều câu hỏi; vui lòng thử lại sau khoảng một phút.");
                    case NONE -> { }
                }
                var response = send(payload, deadline, providerStatus);
                // RT-GEM-RETRY, DEMO-H3: Google answers 503 when the model is briefly overloaded; up to two more
                // tries after growing pauses, each counted against the same daily and per-minute limits. A refused
                // slot or a request budget too short for the pause keeps the last 503.
                for (Duration pause : RETRY_PAUSES) {
                    if (response.status() != 503 || deadline.remaining().compareTo(pause) <= 0) break;
                    diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, model,
                        AiDiagnostics.Cause.PROVIDER_HTTP, deadline.elapsedNanos());
                    Thread.sleep(pause.toMillis());
                    deadline.requireRemaining();
                    if (daily.tryAcquire() != GeminiDailyLimit.Refusal.NONE) break;
                    response = send(payload, deadline, providerStatus);
                }
                int status = response.status();
                if (status == 503) throw failure(HttpStatus.SERVICE_UNAVAILABLE, AiDiagnostics.Cause.PROVIDER_HTTP,
                    OVERLOADED);
                if (status == 429) throw failure(HttpStatus.TOO_MANY_REQUESTS, AiDiagnostics.Cause.QUOTA,
                    "Gemini báo hết hạn mức (HTTP 429); vui lòng thử lại sau hoặc tìm xe ở trang Tìm xe.");
                if (Set.of(400, 401, 403).contains(status)) throw failure(HttpStatus.SERVICE_UNAVAILABLE,
                    AiDiagnostics.Cause.PROVIDER_HTTP, "Gemini từ chối yêu cầu (HTTP " + status + ") — kiểm tra khóa/quyền API.");
                if (status != 200) throw failure(HttpStatus.SERVICE_UNAVAILABLE, AiDiagnostics.Cause.PROVIDER_HTTP,
                    "Gemini không phản hồi kịp hoặc lỗi máy chủ (" + status + ").");
                cause = AiDiagnostics.Cause.ENVELOPE_INVALID;
                JsonNode envelope = json.readTree(response.body());
                if (envelope == null || !envelope.isObject()) throw invalid();
                var block = envelope.path("promptFeedback").path("blockReason");
                if (!block.isMissingNode() && !block.isNull()) throw blocked(block.asText());
                var candidates = envelope.path("candidates");
                if (!candidates.isArray() || candidates.size() != 1) throw invalid();
                var candidate = candidates.get(0);
                String finish = candidate.path("finishReason").asText();
                if ("MAX_TOKENS".equals(finish)) throw failure(HttpStatus.SERVICE_UNAVAILABLE,
                    AiDiagnostics.Cause.PROVIDER_BLOCKED, "Gemini dừng vì vượt giới hạn độ dài câu trả lời.");
                if (!"STOP".equals(finish)) {
                    if (finish.isBlank()) throw invalid();
                    throw blocked(finish);
                }
                var parts = candidate.path("content").path("parts");
                // Gemini 3.x may add an opaque thoughtSignature string next to the text; anything else (functionCall…) is refused.
                if (!parts.isArray() || parts.size() != 1 || !textPart(parts.get(0))) throw invalid();
                cause = AiDiagnostics.Cause.SCHEMA_INVALID;
                T result = validator.apply(json.readTree(parts.get(0).path("text").textValue()));
                deadline.requireRemaining();
                cause = AiDiagnostics.Cause.SUCCESS;
                return result;
            }
        } catch (Failure error) {
            cause = error.cause;
            throw new CallFailure(error.status, error.getMessage(), cause, providerStatus.get());
        } catch (AiProviderCapacity.CapacityExceededException error) {
            cause = AiDiagnostics.Cause.CAPACITY;
            throw new CallFailure(HttpStatus.TOO_MANY_REQUESTS, "Gemini đang trả lời câu hỏi khác; vui lòng thử lại.", cause);
        } catch (Exception error) {
            var transport = AiDiagnostics.transportCause(error);
            if (transport != AiDiagnostics.Cause.UNKNOWN) cause = transport;
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            boolean timed = Set.of(AiDiagnostics.Cause.DEADLINE, AiDiagnostics.Cause.CONNECT,
                AiDiagnostics.Cause.PROVIDER_TIMEOUT, AiDiagnostics.Cause.INTERRUPTED).contains(cause);
            throw new CallFailure(HttpStatus.SERVICE_UNAVAILABLE, timed
                ? "Gemini không phản hồi kịp hoặc lỗi máy chủ (quá thời gian)."
                : "Gemini trả phản hồi không đúng định dạng.", cause, providerStatus.get());
        } finally {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, model, cause, deadline.elapsedNanos());
        }
    }

    private static ChatContract.Reply validate(JsonNode node, List<String> offered, ChatContract.SearchHints hints) {
        if (!fields(node, Set.of("reply", "intent", "citations", "criteria"))) throw invalid();
        String intent = node.path("intent").asText(), reply = node.path("reply").asText();
        boolean search = Set.of("SEARCH_VEHICLES", "ASK_MISSING").contains(intent);
        if (!ChatContract.INTENTS.contains(intent)) throw invalid();
        var codes = search ? List.of("TIM_XE") : "ANSWER".equals(intent)
            ? List.of("TRA_LOI", "CHUA_CO") : List.of("NGOAI_LE", "LAM_HO", "DON_RIENG");
        if (!codes.contains(reply) || !node.path("citations").isArray()) throw invalid();
        var citations = node.path("citations");
        // P8-CITE: an ID that was not offered ("A3", "1") is passed on, not refused: ChatService drops it and records
        // UNKNOWN_CITATION, then answers from the approved text or "no information" instead of an error for the customer.
        if (citations.size() > 2) throw invalid();
        for (var id : citations) if (!id.isTextual()) throw invalid();
        ObjectNode shaped = ((ObjectNode) node).deepCopy();
        // A source on a reply the backend writes itself ("no information", refusals) means nothing; it is dropped.
        if (!"TRA_LOI".equals(reply)) shaped.putArray("citations");
        if (search) shaped.remove("citations");
        else {
            if (!node.path("criteria").isNull()) throw invalid();
            shaped.remove("criteria");
        }
        try { return ChatContract.validate(shaped, offered, hints); }
        catch (DomainException error) { throw invalid(); }
    }

    static Map<String, Object> schema(List<String> ids, ChatContract.SearchHints hints) {
        var criteria = new LinkedHashMap<String, Object>();
        for (String field : List.of("pickupDate", "returnDate", "pickupBranchName", "returnBranchName", "transmission"))
            criteria.put(field, Map.of("type", "STRING", "nullable", true));
        for (String field : List.of("passengers", "budgetVndTotal"))
            criteria.put(field, Map.of("type", "INTEGER", "nullable", true));
        criteria.put("unresolvedFields", Map.of("type", "ARRAY", "maxItems", 6,
            "items", Map.of("type", "STRING", "enum", ChatContract.CRITERIA_FIELDS)));
        // P8-MODEL: the quality wishes ride in the same call; only the approved tag names can be chosen.
        for (String field : List.of("qualityWanted", "qualityDeclined"))
            criteria.put(field, Map.of("type", "ARRAY", "maxItems", ChatQualityWishes.TAGS.size(),
                "items", Map.of("type", "STRING", "enum", ChatQualityWishes.TAGS)));
        criteria.put("qualityOther", Map.of("type", "BOOLEAN"));
        var nullableCriteria = new LinkedHashMap<>(object(criteria));
        nullableCriteria.put("nullable", true);
        var properties = new LinkedHashMap<String, Object>();
        properties.put("reply", Map.of("type", "STRING", "enum",
            List.of("TRA_LOI", "CHUA_CO", "NGOAI_LE", "LAM_HO", "DON_RIENG", "TIM_XE")));
        properties.put("intent", Map.of("type", "STRING", "enum", ChatContract.INTENTS));
        properties.put("citations", Map.of("type", "ARRAY", "maxItems", Math.min(2, ids.size()),
            "items", ids.isEmpty() ? Map.of("type", "STRING") : Map.of("type", "STRING", "enum", ids)));
        properties.put("criteria", nullableCriteria);
        return object(properties);
    }

    private static Map<String, Object> object(Map<String, ?> properties) {
        return Map.of("type", "OBJECT", "properties", properties, "required", List.copyOf(properties.keySet()));
    }

    private LocalHttp.Response send(String payload, AiRequestDeadline deadline,
                                    java.util.concurrent.atomic.AtomicInteger providerStatus) throws Exception {
        providerStatus.set(0);
        try {
            return LocalHttp.send(client, request(payload, deadline), timeout, 32768, deadline, providerStatus::set);
        } catch (Exception error) {
            if (AiDiagnostics.transportCause(error) != AiDiagnostics.Cause.CONNECT
                || deadline.remaining().compareTo(CONNECT_RETRY_PAUSE) <= 0) throw error;
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, model,
                AiDiagnostics.Cause.CONNECT, deadline.elapsedNanos());
            Thread.sleep(CONNECT_RETRY_PAUSE.toMillis());
            deadline.requireRemaining();
            return LocalHttp.send(client, request(payload, deadline), timeout, 32768, deadline, providerStatus::set);
        }
    }

    private HttpRequest request(String payload, AiRequestDeadline deadline) {
        return HttpRequest.newBuilder(endpoint).timeout(deadline.timeoutFor(timeout))
            .header("Content-Type", "application/json").header("x-goog-api-key", key)
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
    }

    private static boolean textPart(JsonNode part) {
        if (part == null || !part.isObject() || !part.path("text").isTextual()) return false;
        var names = new HashSet<String>();
        part.fieldNames().forEachRemaining(names::add);
        names.remove("text");
        if (names.remove("thoughtSignature") && !part.path("thoughtSignature").isTextual()) return false;
        return names.isEmpty();
    }

    private static boolean fields(JsonNode node, Set<String> expected) {
        if (node == null || !node.isObject() || node.size() != expected.size()) return false;
        for (String name : expected) if (!node.has(name)) return false;
        return true;
    }

    /** Only approved reason labels enter exceptions; never echo arbitrary provider text. */
    private static Failure blocked(String code) {
        String reason = switch (code) {
            case "SAFETY" -> "bị chặn vì an toàn (SAFETY)";
            case "RECITATION" -> "nội dung trích dẫn (RECITATION)";
            case "BLOCKLIST" -> "nội dung bị chặn (BLOCKLIST)";
            case "PROHIBITED_CONTENT" -> "nội dung bị cấm (PROHIBITED_CONTENT)";
            case "SPII" -> "thông tin cá nhân nhạy cảm (SPII)";
            case "OTHER" -> "lý do khác (OTHER)";
            default -> "lý do chặn không xác định";
        };
        return failure(HttpStatus.SERVICE_UNAVAILABLE, AiDiagnostics.Cause.PROVIDER_BLOCKED,
            "Gemini từ chối trả lời: " + reason + ".");
    }

    private static Failure invalid() {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, AiDiagnostics.Cause.SCHEMA_INVALID,
            "Gemini trả phản hồi không đúng định dạng.");
    }

    private static Failure failure(HttpStatus status, AiDiagnostics.Cause cause, String message) {
        return new Failure(status, cause, message);
    }

    /** RT-P1-CONFIRM3: the error callers see, as before, carrying the cause the diagnostics recorded. */
    static final class CallFailure extends DomainException {
        final AiDiagnostics.Cause cause;
        /** Actual provider HTTP status, or zero when no HTTP response is available. */
        final int providerStatus;
        CallFailure(HttpStatus status, String message, AiDiagnostics.Cause cause) {
            this(status, message, cause, 0);
        }
        CallFailure(HttpStatus status, String message, AiDiagnostics.Cause cause, int providerStatus) {
            super(status, message); this.cause = cause; this.providerStatus = providerStatus;
        }
    }

    private static final class Failure extends RuntimeException {
        final HttpStatus status;
        final AiDiagnostics.Cause cause;
        Failure(HttpStatus status, AiDiagnostics.Cause cause, String message) {
            super(message); this.status = status; this.cause = cause;
        }
    }
}
