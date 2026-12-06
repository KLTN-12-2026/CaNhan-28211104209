package com.carrental.modules.ai.parser;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.function.Function;
import org.springframework.http.HttpStatus;

/**
 * Test double for the criteria reader: no network. Each call is handed to a script as a {@link Call} (the customer's
 * redacted text, the system prompt and the catalog's branch names) and the script answers with an HTTP-like status and
 * the model's JSON content. The content goes through {@link CriteriaExtractionContract#read} unchanged, so the
 * contract and validation the Gemini adapter applies are what the tests exercise; the Gemini transport is covered by
 * {@code GeminiCriteriaParserTest}.
 */
public class ScriptedCriteriaParser implements CriteriaParser {
    public record Call(String text, String system, List<String> branchNames) {}

    public record Response(int status, String content) {
        public static Response ok(String content) { return new Response(200, content); }
    }

    public static final String UNAVAILABLE = "Chưa đọc được nhu cầu bằng AI; hãy dùng biểu mẫu.";

    private final ObjectMapper json = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Function<Call, Response> script;
    private final AiProviderCapacity capacity;
    private final AiDiagnostics diagnostics;
    public final List<Call> calls = new java.util.concurrent.CopyOnWriteArrayList<>();

    public ScriptedCriteriaParser(Function<Call, Response> script) { this(script, null, new AiDiagnostics()); }

    public ScriptedCriteriaParser(Function<Call, Response> script, AiProviderCapacity capacity, AiDiagnostics diagnostics) {
        this.script = script;
        this.capacity = capacity;
        this.diagnostics = diagnostics;
    }

    @Override public Extraction parse(String text) {
        return parse(text, AiRequestDeadline.start(AiRequestDeadline.Operation.CRITERIA_EXTRACTION), null);
    }

    @Override public Extraction parse(String text, AiRequestDeadline deadline) { return parse(text, deadline, null); }

    @Override public Extraction parse(String text, AiRequestDeadline deadline, List<String> branchNames) {
        try {
            deadline.requireRemaining();
        } catch (AiRequestDeadline.DeadlineExceededException error) {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, "scripted",
                AiDiagnostics.Cause.DEADLINE, deadline.elapsedNanos());
            throw unavailable();
        }
        AiProviderCapacity.Permit permit = null;
        if (capacity != null) {
            try {
                permit = capacity.acquire(AiProviderCapacity.Provider.GEMINI);
            } catch (AiProviderCapacity.CapacityExceededException error) {
                diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, "scripted",
                    AiDiagnostics.Cause.CAPACITY, deadline.elapsedNanos());
                throw new DomainException(HttpStatus.TOO_MANY_REQUESTS, "Trợ lý đang xử lý yêu cầu khác; vui lòng thử lại.");
            }
        }
        AiDiagnostics.Cause cause = AiDiagnostics.Cause.UNKNOWN;
        var stage = new CriteriaExtractionContract.Stage();
        try {
            var call = new Call(text, CriteriaExtractionContract.prompt(branchNames), branchNames);
            calls.add(call);
            var response = script.apply(call);
            if (response.status() != 200) {
                cause = AiDiagnostics.Cause.PROVIDER_HTTP;
                throw unavailable();
            }
            cause = AiDiagnostics.Cause.ENVELOPE_INVALID;
            if (response.content() == null || response.content().length() > 4096) throw unavailable();
            cause = AiDiagnostics.Cause.SCHEMA_INVALID;
            var result = CriteriaExtractionContract.read(json, response.content(), branchNames, deadline, stage);
            cause = AiDiagnostics.Cause.SUCCESS;
            return result;
        } catch (DomainException error) {
            throw error;
        } catch (Exception error) {
            throw unavailable();
        } finally {
            if (permit != null) permit.close();
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.GEMINI, "scripted", cause,
                stage.stage, stage.field, deadline.elapsedNanos());
        }
    }

    private static DomainException unavailable() {
        return new DomainException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
    }
}
