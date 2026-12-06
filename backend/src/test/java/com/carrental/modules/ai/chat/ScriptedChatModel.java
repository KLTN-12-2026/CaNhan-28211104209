package com.carrental.modules.ai.chat;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.springframework.http.HttpStatus;

/**
 * Test double for the chat model: no network. Each call is handed to a script as a {@link Call} (what a provider
 * would be sent) and the script answers with an HTTP-like status and the model's JSON content. The content goes
 * through {@link ChatContract#validate} unchanged, so {@link ChatService}'s own grounding and safety checks are what
 * the chat tests exercise; the provider adapter's transport is covered by {@code GeminiChatModelTest}.
 */
public class ScriptedChatModel implements ChatModel {
    /**
     * One call: {@code system} is the format rules, the prompt's system part and the branch line, in that order;
     * {@code messages} are the prompt's turns (role, content) with the system message first. For the second look
     * ({@code confirming}), {@code question} and {@code answer} are set and {@code messages} is empty.
     */
    public record Call(boolean confirming, String system, List<Map<String, String>> messages, List<String> passageIds,
                       ChatContract.SearchHints hints, String question, String answer) {
        /** The last message's content (the customer's question for an ask). */
        public String lastContent() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1).get("content"); }
    }

    public record Response(int status, String content) {
        public static Response ok(String content) { return new Response(200, content); }
    }

    public static final String CONFIRMED = "{\"y_chinh\":\"x\",\"kq\":\"co\"}";

    private final ObjectMapper json = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Function<Call, Response> script;
    private final AiProviderCapacity capacity;
    private final AiDiagnostics diagnostics;
    public final List<Call> asks = new java.util.concurrent.CopyOnWriteArrayList<>();
    public final AtomicInteger confirmCalls = new AtomicInteger();

    public ScriptedChatModel(Function<Call, Response> script) { this(script, null, new AiDiagnostics()); }

    public ScriptedChatModel(Function<Call, Response> script, AiProviderCapacity capacity, AiDiagnostics diagnostics) {
        this.script = script;
        this.capacity = capacity;
        this.diagnostics = diagnostics;
    }

    /** Every ask answers {@code content}; every second look confirms. */
    public static ScriptedChatModel answering(java.util.function.Supplier<String> content) {
        return new ScriptedChatModel(call -> Response.ok(call.confirming() ? CONFIRMED : content.get()));
    }

    @Override public String provider() { return "scripted"; }
    @Override public String model() { return "scripted"; }

    @Override
    public ChatContract.Reply ask(ChatPromptBuilder.Prompt prompt, AiRequestDeadline deadline, ChatContract.SearchHints hints) {
        try {
            deadline.requireRemaining();
        } catch (AiRequestDeadline.DeadlineExceededException error) {
            record(deadline, AiDiagnostics.Cause.DEADLINE);
            throw unavailable();
        }
        AiProviderCapacity.Permit permit = null;
        if (capacity != null) {
            try {
                permit = capacity.acquire(AiProviderCapacity.Provider.GEMINI);
            } catch (AiProviderCapacity.CapacityExceededException error) {
                record(deadline, AiDiagnostics.Cause.CAPACITY);
                throw new DomainException(HttpStatus.TOO_MANY_REQUESTS, "Trợ lý đang trả lời câu hỏi khác; vui lòng thử lại.");
            }
        }
        AiDiagnostics.Cause cause = AiDiagnostics.Cause.UNKNOWN;
        try {
            var messages = new ArrayList<Map<String, String>>();
            String system = "";
            for (var m : prompt.messages()) {
                String content = m.content();
                if ("system".equals(m.role())) {
                    content = ChatContract.FORMAT_RULES + m.content() + ChatContract.branchLine(hints);
                    system = content;
                }
                messages.add(Map.of("role", m.role(), "content", content));
            }
            var call = new Call(false, system, List.copyOf(messages), prompt.passageIds(), hints, null, null);
            asks.add(call);
            var response = script.apply(call);
            if (response.status() != 200) {
                cause = AiDiagnostics.Cause.PROVIDER_HTTP;
                throw unavailable();
            }
            cause = AiDiagnostics.Cause.ENVELOPE_INVALID;
            if (response.content() == null || response.content().length() > 8192) throw unavailable();
            cause = AiDiagnostics.Cause.SCHEMA_INVALID;
            var reply = ChatContract.validate(json.readTree(response.content()), prompt.passageIds(), hints);
            deadline.requireRemaining();
            cause = AiDiagnostics.Cause.SUCCESS;
            return reply;
        } catch (DomainException error) {
            throw error;
        } catch (Exception error) {
            throw unavailable();
        } finally {
            if (permit != null) permit.close();
            record(deadline, cause);
        }
    }

    @Override
    public boolean confirms(String question, String answer, AiRequestDeadline deadline) {
        return confirmation(question, answer, deadline).confirmed();
    }

    /** "co" confirms, "khong" rejects; a non-200 status or any other content is UNAVAILABLE with the cause. */
    @Override
    public Confirmation confirmation(String question, String answer, AiRequestDeadline deadline) {
        confirmCalls.incrementAndGet();
        var response = script.apply(new Call(true, ChatContract.CONFIRM_RULES, List.of(), List.of(),
            ChatContract.SearchHints.NONE, question, answer));
        if (response.status() != 200) return Confirmation.unavailable(AiDiagnostics.Cause.PROVIDER_HTTP);
        JsonNode node;
        try {
            node = json.readTree(response.content());
        } catch (Exception error) {
            return Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID);
        }
        if (node == null || !node.isObject() || node.size() != 2 || !node.path("y_chinh").isTextual()
                || node.path("y_chinh").textValue().length() > 60)
            return Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID);
        String verdict = node.path("kq").isTextual() ? node.path("kq").textValue() : "";
        if ("co".equals(verdict)) return Confirmation.CONFIRMED;
        if ("khong".equals(verdict)) return Confirmation.REJECTED;
        return Confirmation.unavailable(AiDiagnostics.Cause.SCHEMA_INVALID);
    }

    private void record(AiRequestDeadline deadline, AiDiagnostics.Cause cause) {
        diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, "scripted", cause, deadline.elapsedNanos());
    }

    private static DomainException unavailable() {
        return new DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Trợ lý chưa trả lời được lúc này; vui lòng thử lại sau.");
    }
}
