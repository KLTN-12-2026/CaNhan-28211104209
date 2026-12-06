package com.carrental.modules.ai.parser;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiProviderCapacity.Provider;
import com.carrental.modules.ai.AiRequestDeadline;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Local inference only. Callers must resolve names against the authoritative catalog. */
@Component
@ConditionalOnProperty(name="app.qwen-parser-enabled", havingValue="true")
public class QwenCriteriaParser implements CriteriaParser {
    private final ObjectMapper json;
    private final URI endpoint;
    private final Duration timeout;
    private final String model;
    private final AiProviderCapacity capacity;
    private final AiDiagnostics diagnostics;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
        .followRedirects(HttpClient.Redirect.NEVER).build();

    /** P1-M1.3: shared Ollama runtime settings; the configured bean replaces the default in a Spring context. */
    private com.carrental.modules.ai.QwenRuntimeOptions runtime = com.carrental.modules.ai.QwenRuntimeOptions.DEFAULT;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRuntimeOptions(com.carrental.modules.ai.QwenRuntimeOptions runtime) { this.runtime = runtime; }

    @org.springframework.beans.factory.annotation.Autowired
    public QwenCriteriaParser(
            ObjectMapper mapper,
            @org.springframework.beans.factory.annotation.Value("${app.qwen-model:qwen3:4b}") String model,
            ObjectProvider<AiProviderCapacity> capacity,
            AiDiagnostics diagnostics) {
        this(mapper, URI.create("http://127.0.0.1:11434/api/chat"), Duration.ofSeconds(60), model,
            capacity.getIfAvailable(AiProviderCapacity::new), diagnostics);
    }
    QwenCriteriaParser(ObjectMapper mapper, String model) {
        this(mapper, URI.create("http://127.0.0.1:11434/api/chat"), Duration.ofSeconds(60), model, new AiProviderCapacity());
    }
    QwenCriteriaParser(ObjectMapper mapper, URI endpoint, Duration timeout) {
        this(mapper, endpoint, timeout, "qwen3:8b", new AiProviderCapacity());
    }
    QwenCriteriaParser(ObjectMapper mapper, URI endpoint, Duration timeout, String model) {
        this(mapper, endpoint, timeout, model, new AiProviderCapacity());
    }
    public QwenCriteriaParser(ObjectMapper mapper, URI endpoint, Duration timeout, String model, AiProviderCapacity capacity) {
        this(mapper, endpoint, timeout, model, capacity, new AiDiagnostics());
    }
    public QwenCriteriaParser(
            ObjectMapper mapper,
            URI endpoint,
            Duration timeout,
            String model,
            AiProviderCapacity capacity,
            AiDiagnostics diagnostics) {
        if(!Set.of("qwen3:8b","qwen3:4b").contains(model))throw new IllegalArgumentException("Chỉ hỗ trợ Qwen3 cục bộ4B/8B.");
        this.model=model;
        if (!"http".equals(endpoint.getScheme()) || !"127.0.0.1".equals(endpoint.getHost())
            || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null || endpoint.getFragment()!=null)
            throw new IllegalArgumentException("Qwen chỉ được chạy trên loopback.");
        this.endpoint=endpoint; this.timeout=timeout; this.capacity=capacity; this.diagnostics=diagnostics;
        this.json=mapper.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }
    @Override public Extraction parse(String text) {
        return parse(text, AiRequestDeadline.start(AiRequestDeadline.Operation.CRITERIA_EXTRACTION));
    }
    @Override public Extraction parse(String text, AiRequestDeadline deadline) {
        return parse(text,deadline,null);
    }
    public Extraction parse(String text,AiRequestDeadline deadline,List<String> branchNames) {
        if(text==null || text.isBlank() || text.length()>1000) throw DomainException.bad("Nhập nhu cầu từ 1 đến 1000 ký tự.");
        try {
            deadline.requireRemaining();
        } catch (AiRequestDeadline.DeadlineExceededException error) {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.QWEN, model,
                AiDiagnostics.Cause.DEADLINE, deadline.elapsedNanos());
            throw unavailable();
        }
        AiProviderCapacity.Permit permit;
        try {
            permit = capacity.acquire(Provider.QWEN);
        } catch (AiProviderCapacity.CapacityExceededException error) {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.QWEN, model,
                AiDiagnostics.Cause.CAPACITY, deadline.elapsedNanos());
            throw new DomainException(HttpStatus.TOO_MANY_REQUESTS,"Trợ lý đang xử lý yêu cầu khác; vui lòng thử lại.");
        }
        AiDiagnostics.Cause cause = AiDiagnostics.Cause.UNKNOWN;
        AiDiagnostics.SchemaStage schemaStage = AiDiagnostics.SchemaStage.NONE;
        AiDiagnostics.SchemaField schemaField = AiDiagnostics.SchemaField.NONE;
        try (permit) {
            var body=Map.of("model",model,"think",false,"stream",false,"keep_alive",runtime.keepAlive(),
                "format",CriteriaExtractionContract.schema(text,branchNames),
                "options",runtime.modelOptions(),
                "messages",List.of(Map.of("role","system","content",CriteriaExtractionContract.prompt(branchNames)),Map.of("role","user","content",text)));
            Duration callTimeout=deadline.timeoutFor(timeout);
            var request=HttpRequest.newBuilder(endpoint).timeout(callTimeout).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            deadline.requireRemaining();
            var response=com.carrental.modules.ai.LocalHttp.send(client,request,timeout,16384,deadline);
            if(response.status()!=200) {
                cause=AiDiagnostics.Cause.PROVIDER_HTTP;
                throw unavailable();
            }
            cause=AiDiagnostics.Cause.ENVELOPE_INVALID;
            var envelope=json.readTree(response.body());var message=envelope.path("message");
            if(!envelope.path("done").asBoolean() || !"stop".equals(envelope.path("done_reason").asText())
                || !"assistant".equals(message.path("role").asText()) || message.has("tool_calls")
                || !message.path("content").isTextual())throw unavailable();
            String content=message.path("content").textValue();if(content.length()>4096)throw unavailable();
            cause=AiDiagnostics.Cause.SCHEMA_INVALID;
            var stage=new CriteriaExtractionContract.Stage();
            try {
                var result=CriteriaExtractionContract.read(json,content,branchNames,deadline,stage);
                cause=AiDiagnostics.Cause.SUCCESS;
                return result;
            } finally { schemaStage=stage.stage; schemaField=stage.field; }
        } catch(DomainException error){throw error;}
        catch(InterruptedException error){cause=AiDiagnostics.Cause.INTERRUPTED;Thread.currentThread().interrupt();throw unavailable();}
        catch(Exception error){
            AiDiagnostics.Cause transportCause=AiDiagnostics.transportCause(error);
            if(transportCause!=AiDiagnostics.Cause.UNKNOWN)cause=transportCause;
            throw unavailable();
        } finally {
            diagnostics.record(deadline.operation(), AiDiagnostics.Provider.QWEN, model, cause,
                schemaStage, schemaField, deadline.elapsedNanos());
        }
    }
    private static DomainException unavailable(){return new DomainException(HttpStatus.SERVICE_UNAVAILABLE,"Chưa đọc được nhu cầu bằng Qwen; hãy dùng biểu mẫu.");}
}
