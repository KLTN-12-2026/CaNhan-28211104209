package com.carrental.modules.ai.knowledge;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * G3 (26/11/2026): the combined lexical + meaning ranking behind {@code app.ai-hybrid-retrieval}. A stub Ollama gives
 * each entry's sample questions the unit vector of that entry, and the question the vector the test sets, so the
 * cosine to each entry is exact.
 */
class KnowledgeHybridRetrievalTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final List<String> IDS = KB.entries().stream().filter(e -> e.kind() == KnowledgeBase.Kind.ANSWER)
        .map(KnowledgeBase.Entry::id).toList();
    final AtomicReference<double[]> query = new AtomicReference<>();
    final AtomicInteger status = new AtomicInteger(200);
    final AtomicInteger calls = new AtomicInteger();
    final AtomicReference<String> lastBody = new AtomicReference<>();
    HttpServer stub;
    KnowledgeRetriever lexical, hybrid;

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/embed", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastBody.set(body);
            calls.incrementAndGet();
            var input = JSON.readTree(body).path("input");
            var vectors = new ArrayList<double[]>();
            for (var t : input) {
                String text = t.asText();
                if (text.startsWith(KnowledgeEmbeddings.INSTRUCTION)) vectors.add(query.get());
                else vectors.add(unit(ownerOf(text)));
            }
            byte[] out = JSON.writeValueAsString(Map.of("model", "qwen3-embedding:0.6b-q8_0", "embeddings", vectors))
                .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), out.length);
            try (var o = exchange.getResponseBody()) { o.write(out); }
        });
        stub.start();
        lexical = new KnowledgeRetriever(KB);
        hybrid = new KnowledgeRetriever(KB);
        hybrid.setEmbeddings(embeddings(stub.getAddress().getPort()));
    }

    @AfterEach
    void stop() { if (stub != null) stub.stop(0); }

    KnowledgeEmbeddings embeddings(int port) {
        return new KnowledgeEmbeddings(JSON, KB, URI.create("http://127.0.0.1:" + port + "/api/embed"),
            "qwen3-embedding:0.6b-q8_0", Duration.ofSeconds(2), 0);
    }

    static String ownerOf(String sample) {
        return KB.entries().stream().filter(e -> e.kind() == KnowledgeBase.Kind.ANSWER && e.questions().contains(sample))
            .findFirst().orElseThrow().id();
    }

    /** One more dimension than entries: the last one is "about nothing in the knowledge". */
    static double[] unit(String id) {
        var v = new double[IDS.size() + 1];
        v[id == null ? IDS.size() : IDS.indexOf(id)] = 1;
        return v;
    }

    /** A question whose cosine is {@code c} to entry {@code id} and about 0 to every other entry. */
    static double[] close(String id, double c) {
        var v = new double[IDS.size() + 1];
        v[IDS.indexOf(id)] = c;
        v[IDS.size()] = Math.sqrt(1 - c * c);
        return v;
    }

    static List<String> ids(List<KnowledgeRetriever.Match> m) { return m.stream().map(x -> x.entry().id()).toList(); }

    @Test
    void anEntryCloseInMeaningIsOfferedEvenWithNoSharedWordButKeepsItsLexicalScore() {
        String msg = "Bên mình có mang xe tới tận khách sạn cho khách không?";
        query.set(close("K-H07", 0.9));
        var got = hybrid.candidates(msg);
        assertEquals("K-H07", got.get(0).entry().id(), ids(got).toString());
        double lex = lexical.candidates(msg).stream().filter(m -> m.entry().id().equals("K-H07")).mapToDouble(KnowledgeRetriever.Match::score)
            .findFirst().orElse(0);
        // The score handed on is the lexical one, so the confirmation rule (below 0.3) still applies to it.
        assertEquals(lex, got.get(0).score(), 1e-9);
        assertTrue(got.size() <= KnowledgeRetriever.HYBRID_CANDIDATES, "G4: at most 4 when ranked together");
    }

    @Test
    void aWordsOnlyQuestionMeaningNothingInTheKnowledgeGetsNoCandidate() {
        query.set(unit(null)); // cosine 0 to every entry
        assertEquals(List.of(), hybrid.candidates("Viết cho tôi một bài thơ về mùa thu."));
        // Meaning just below the floor adds nothing either.
        query.set(close("K-H07", KnowledgeRetriever.MEANING_MIN - 0.01));
        assertEquals(List.of(), hybrid.candidates("Viết cho tôi một bài thơ về mùa thu."));
    }

    @Test
    void lexicalCandidatesStayWhenMeaningAgreesAndTheBestCombinedLeads() {
        String msg = "Có phải đặt cọc không?";
        query.set(close("K-B07", 0.95));
        var got = hybrid.candidates(msg);
        assertEquals("K-B07", got.get(0).entry().id());
        assertTrue(ids(got).containsAll(ids(lexical.candidates(msg)).subList(0, 1)));
    }

    @Test
    void withTheFlagOffOrOllamaFailingTheLexicalCandidatesAreKeptExactly() {
        for (String msg : List.of("Có phải đặt cọc không?", "Thuê xe cần giấy tờ gì?", "Viết cho tôi một bài thơ.")) {
            assertEquals(lexical.candidates(msg), new KnowledgeRetriever(KB).candidates(msg), msg);
            assertFalse(new KnowledgeRetriever(KB).hybridConfigured());
        }
        status.set(500);
        query.set(close("K-H07", 0.9));
        var failing = new KnowledgeRetriever(KB);
        failing.setEmbeddings(embeddings(stub.getAddress().getPort()));
        assertEquals(lexical.candidates("Có phải đặt cọc không?"), failing.candidates("Có phải đặt cọc không?"));
        assertEquals(java.util.Optional.empty(), failing.followUp("phí phát sinh bao nhiêu"));
        // Nothing listens: lexical again, no exception.
        int port = stub.getAddress().getPort();
        stub.stop(0);
        var down = new KnowledgeRetriever(KB);
        down.setEmbeddings(embeddings(port));
        assertEquals(lexical.candidates("Thuê xe cần giấy tờ gì?"), down.candidates("Thuê xe cần giấy tờ gì?"));
        stub = null;
    }

    @Test
    void sampleQuestionsAreEmbeddedOnceAndARepeatedQuestionIsCached() {
        query.set(close("K-B07", 0.9));
        hybrid.candidates("Tiền giữ chỗ phải đưa trước bao nhiêu?");
        int afterFirst = calls.get();
        assertEquals(2, afterFirst, "one call for the sample questions, one for the question");
        hybrid.candidates("Tiền giữ chỗ phải đưa trước bao nhiêu?");
        assertEquals(afterFirst, calls.get());
        hybrid.candidates("Một câu khác hẳn về tiền giữ chỗ?");
        assertEquals(afterFirst + 1, calls.get());
        assertTrue(lastBody.get().contains("\"num_gpu\":0"), "the embedding model is kept off the GPU by default");
    }

    @Test
    void aFurtherQuestionsButtonComesFromTheCombinedRankingFromItsThresholdOn() {
        // Words the knowledge never uses, so only the meaning counts.
        String further = "qzx wvy kpj";
        assertEquals(List.of(), lexical.candidates(further));
        query.set(close("K-B03", 0.95));
        assertEquals("K-B03", hybrid.followUp(further).orElseThrow().id());
        query.set(close("K-B03", 0.60)); // combined about 0.06: below the button threshold (a new text: vectors are cached)
        assertTrue(hybrid.followUp("qzx wvy kpj mnb").isEmpty());
        assertTrue(lexical.followUp(further).isEmpty(), "off: the caller keeps its lexical rule");
    }

    @Test
    void aCitedEntryRankedConfidentlyByTheCombinedScoreSkipsTheConfirmationOnlyWhenOn() {
        // Words the knowledge never uses, so the combined score is the meaning part alone: 0.5 x (cos - 0.55) / 0.45.
        query.set(close("K-H07", 0.95)); // combined 0.44
        assertTrue(hybrid.confidentByMeaning("qzx wvy kpj", "K-H07"));
        assertFalse(hybrid.confidentByMeaning("qzx wvy kpj", "K-B07"), "only the entry ranked that high");
        query.set(close("K-H07", 0.85)); // combined 0.33: below 0.4, still confirmed
        assertFalse(hybrid.confidentByMeaning("qzx wvy kpj lmn", "K-H07"));
        assertFalse(lexical.confidentByMeaning("Có giao xe tận nhà không?", "K-H07"), "off: the lexical rule alone");
    }

    @Test
    void onlyTheAllowedLocalModelOnLoopbackIsAccepted() {
        assertThrows(IllegalArgumentException.class, () -> new KnowledgeEmbeddings(JSON, KB, URI.create("http://127.0.0.1:1/api/embed"),
            "bge-m3", Duration.ofSeconds(1), 0));
        for (String url : List.of("http://10.0.0.5:11434/api/embed", "https://127.0.0.1:11434/api/embed", "http://u@127.0.0.1:11434/api/embed",
                "http://127.0.0.1:11434/api/embed?x=1"))
            assertThrows(IllegalArgumentException.class, () -> new KnowledgeEmbeddings(JSON, KB, URI.create(url),
                "qwen3-embedding:0.6b-q8_0", Duration.ofSeconds(1), 0), url);
        assertThrows(IllegalArgumentException.class, () -> new KnowledgeEmbeddings(JSON, KB, URI.create("http://127.0.0.1:1/api/embed"),
            "qwen3-embedding:0.6b-q8_0", Duration.ofSeconds(1), -1));
    }
}
