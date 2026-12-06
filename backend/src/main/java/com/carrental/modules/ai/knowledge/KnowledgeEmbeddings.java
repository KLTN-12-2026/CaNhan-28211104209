package com.carrental.modules.ai.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * G3 (26/11/2026): how close a customer question is in meaning to each ANSWER entry's sample questions, from a small
 * local embedding model served by Ollama on loopback. Only built when {@code app.ai-hybrid-retrieval=true}; off by
 * default. The sample questions are embedded once, on first use; each question costs one call. Any failure (Ollama
 * down, model missing, timeout, malformed reply) gives {@code null}, and the caller keeps the lexical retrieval:
 * the embedding only reorders and widens what the model may choose from, it never grounds an answer by itself.
 */
@Component
@ConditionalOnProperty(name = "app.ai-hybrid-retrieval", havingValue = "true")
public class KnowledgeEmbeddings {
    static final Set<String> MODELS = Set.of("qwen3-embedding:0.6b-q8_0");
    /** Qwen3-Embedding is trained with an instruction on the query side only. */
    static final String INSTRUCTION = "Instruct: Cho câu hỏi của khách thuê xe, tìm câu hỏi thường gặp có cùng ý để trả lời\nQuery: ";
    static final int CACHE = 64;
    private static final Logger log = LoggerFactory.getLogger(KnowledgeEmbeddings.class);

    private final ObjectMapper json;
    private final URI endpoint;
    private final String model;
    private final Duration timeout;
    private final Integer numGpu;
    private final List<KnowledgeBase.Entry> entries;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
        .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<String, float[]> recent = new LinkedHashMap<>(CACHE, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, float[]> e) { return size() > CACHE; }
    };
    /** Sample-question vectors and the entry each belongs to; null until the first successful load. */
    private volatile float[][] samples;
    private volatile String[] sampleEntry;
    private boolean warned;

    @Autowired
    public KnowledgeEmbeddings(ObjectMapper mapper, KnowledgeBase knowledge,
                               @Value("${app.ai-embedding-model:qwen3-embedding:0.6b-q8_0}") String model,
                               @Value("${app.ai-embedding-num-gpu:0}") String numGpu) {
        this(mapper, knowledge, URI.create("http://127.0.0.1:11434/api/embed"), model, Duration.ofSeconds(3),
            numGpu == null || numGpu.isBlank() ? null : Integer.valueOf(numGpu.strip()));
    }

    public KnowledgeEmbeddings(ObjectMapper mapper, KnowledgeBase knowledge, URI endpoint, String model, Duration timeout, Integer numGpu) {
        if (!MODELS.contains(model)) throw new IllegalArgumentException("Model embedding không nằm trong danh sách cho phép.");
        if (!"http".equals(endpoint.getScheme()) || !"127.0.0.1".equals(endpoint.getHost())
            || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null)
            throw new IllegalArgumentException("Embedding chỉ được chạy trên loopback.");
        if (numGpu != null && (numGpu < 0 || numGpu > 999))
            throw new IllegalArgumentException("app.ai-embedding-num-gpu phải là số nguyên từ 0 đến 999 hoặc để trống.");
        this.json = mapper;
        this.endpoint = endpoint;
        this.model = model;
        this.timeout = timeout;
        this.numGpu = numGpu;
        this.entries = knowledge.entries().stream().filter(e -> e.kind() == KnowledgeBase.Kind.ANSWER).toList();
    }

    /** Entry id → the best cosine between the question and that entry's sample questions; null when unavailable. */
    public Map<String, Double> similarities(String text) {
        if (text == null || text.isBlank()) return null;
        if (!loaded()) return null;
        float[] q;
        synchronized (recent) { q = recent.get(text); }
        if (q == null) {
            var v = embed(List.of(INSTRUCTION + text));
            if (v == null || v.length != 1) return null;
            q = v[0];
            synchronized (recent) { recent.put(text, q); }
        }
        var out = new HashMap<String, Double>();
        float[][] s = samples;
        String[] owner = sampleEntry;
        for (int i = 0; i < s.length; i++) {
            if (s[i].length != q.length) return null;
            double c = 0;
            for (int k = 0; k < q.length; k++) c += q[k] * s[i][k];
            out.merge(owner[i], c, Math::max);
        }
        return out;
    }

    private synchronized boolean loaded() {
        if (samples != null) return true;
        var texts = new ArrayList<String>();
        var owner = new ArrayList<String>();
        for (var e : entries) for (String q : e.questions()) { texts.add(q); owner.add(e.id()); }
        var v = embed(texts);
        if (v == null || v.length != texts.size()) return false;
        sampleEntry = owner.toArray(String[]::new);
        samples = v;
        return true;
    }

    /** Unit vectors for the texts, in order; null on any failure. */
    float[][] embed(List<String> texts) {
        try {
            var body = new LinkedHashMap<String, Object>();
            body.put("model", model);
            body.put("input", texts);
            body.put("keep_alive", "30m");
            if (numGpu != null) body.put("options", Map.of("num_gpu", numGpu));
            var request = HttpRequest.newBuilder(endpoint).timeout(texts.size() > 1 ? timeout.multipliedBy(20) : timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) return failed("HTTP " + response.statusCode());
            JsonNode list = json.readTree(response.body()).path("embeddings");
            if (!list.isArray() || list.size() != texts.size()) return failed("malformed reply");
            var out = new float[list.size()][];
            for (int i = 0; i < list.size(); i++) {
                var row = list.get(i);
                if (!row.isArray() || row.isEmpty()) return failed("malformed vector");
                var v = new float[row.size()];
                double n = 0;
                for (int k = 0; k < v.length; k++) { v[k] = (float) row.get(k).asDouble(); n += v[k] * v[k]; }
                if (n == 0) return failed("zero vector");
                float inv = (float) (1 / Math.sqrt(n));
                for (int k = 0; k < v.length; k++) v[k] *= inv;
                out[i] = v;
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed("interrupted");
        } catch (Exception e) {
            return failed(e.getClass().getSimpleName());
        }
    }

    private float[][] failed(String why) {
        // No question text in the log; one warning, then debug, so a stopped Ollama does not flood it.
        if (!warned) { log.warn("ai_embedding_unavailable reason={} (lexical retrieval kept)", why); warned = true; }
        else log.debug("ai_embedding_unavailable reason={}", why);
        return null;
    }
}
