package com.carrental.modules.ai.chat;

import java.util.ArrayDeque;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * R7 (REVIEW #17): where the time of one chat question goes. Durations, counts and the outcome label only; never the
 * question, the reply, criteria values or who asked. One log line per question, and the most recent records in memory
 * for tests and the evaluation runner.
 */
@Component
public class ChatTimings {
    static final int KEPT = 200;
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatTimings.class);

    /**
     * One question. {@code intent} is null when the request ended in an error ({@code status} then says which);
     * {@code modelMs}, {@code usage} and {@code searchMs} are null when that stage did not run. {@code confirm} is the
     * second look's {@link Confirmation#label()} (RT-P1-CONFIRM3), null when it did not run.
     */
    public record Timing(String intent, int status, boolean modelCalled, boolean answeredWithoutModel, long retrieveMs,
                         Long branchesMs, int branchReads, Long modelMs, QwenChatModel.Usage usage, Long searchMs,
                         long totalMs, String confirm) {}

    /**
     * R1 (AI-LIVE-DIAG): which layer decided one answer, for the evaluation runner only. Off unless
     * {@code app.ai-chat-trace-enabled=true}; kept in memory, never logged. Guard names, the model's own intent and
     * knowledge IDs, the IDs offered in the prompt and whether the first of several questions was asked; never the
     * question, the reply or who asked. An ID the model gave that is not shaped like one is {@value #INVALID_ID}.
     */
    public record Trace(String intent, List<String> guards, String draftIntent, List<String> draftCitations,
                        List<String> passageIds, String asked, String confirm) {}

    static final String INVALID_ID = "INVALID";
    private static final Pattern KNOWLEDGE_ID = Pattern.compile("K-[A-Z]\\d{2}");
    private static final java.util.Set<String> INTENTS = java.util.Set.of("ANSWER", "SEARCH_VEHICLES", "ASK_MISSING",
        "OUT_OF_SCOPE", "CLARIFY");

    private final ArrayDeque<Timing> recent = new ArrayDeque<>();
    private final ArrayDeque<Trace> traces = new ArrayDeque<>();
    private final boolean traceEnabled;

    public ChatTimings() { this(false); }

    @Autowired
    public ChatTimings(@Value("${app.ai-chat-trace-enabled:false}") boolean traceEnabled) {
        this.traceEnabled = traceEnabled;
    }

    public boolean traceEnabled() { return traceEnabled; }

    /** Kept only when tracing is on; nothing of it reaches the log. */
    void trace(Trace t) {
        if (!traceEnabled) return;
        synchronized (traces) {
            if (traces.size() == KEPT) traces.removeFirst();
            traces.addLast(t);
        }
    }

    /** Oldest first; empty unless tracing is on. */
    public List<Trace> recentTraces() {
        synchronized (traces) { return List.copyOf(traces); }
    }

    public void add(Timing t) {
        synchronized (recent) {
            if (recent.size() == KEPT) recent.removeFirst();
            recent.addLast(t);
        }
        var u = t.usage();
        LOGGER.info("ai_chat_timing intent={} status={} model_called={} without_model={} retrieve_ms={} branches_ms={} "
                + "branch_reads={} model_ms={} ollama_total_ms={} ollama_load_ms={} prompt_tokens={} prompt_ms={} "
                + "output_tokens={} output_ms={} search_ms={} total_ms={} confirm={}",
            t.intent(), t.status(), t.modelCalled(), t.answeredWithoutModel(), t.retrieveMs(), t.branchesMs(),
            t.branchReads(), t.modelMs(), u == null ? null : u.totalMs(), u == null ? null : u.loadMs(),
            u == null ? null : u.promptTokens(), u == null ? null : u.promptMs(), u == null ? null : u.outputTokens(),
            u == null ? null : u.outputMs(), t.searchMs(), t.totalMs(), t.confirm());
    }

    /** Oldest first. */
    public List<Timing> recent() {
        synchronized (recent) { return List.copyOf(recent); }
    }

    /** Collects one question's stages; not thread-safe, one per request. */
    static final class Clock {
        private final long started = System.nanoTime();
        long retrieveNanos;
        Long branchesNanos;
        int branchReads;
        Long modelNanos;
        QwenChatModel.Usage usage;
        Long searchNanos;
        boolean modelCalled;
        boolean answeredWithoutModel;
        /** R1: the model's own label and IDs before any check, the IDs offered in the prompt, the question asked. */
        String draftIntent;
        List<String> draftCitations = List.of();
        List<String> passageIds = List.of();
        boolean firstPartAsked;
        /** RT-P1-CONFIRM3: the second look's label, when it ran. */
        String confirm;

        static long since(long start) { return System.nanoTime() - start; }

        void drafted(String intent, List<String> citations) {
            draftIntent = intent == null ? null : INTENTS.contains(intent) ? intent : INVALID_ID;
            draftCitations = citations == null ? List.of() : citations.stream().map(Clock::id).toList();
        }

        Trace trace(String intent, List<? extends Enum<?>> guards) {
            return new Trace(intent, guards.stream().map(Enum::name).toList(), draftIntent, draftCitations, passageIds,
                firstPartAsked ? "part1" : "full", confirm);
        }

        private static String id(String s) { return s != null && KNOWLEDGE_ID.matcher(s).matches() ? s : INVALID_ID; }

        Timing finish(String intent, int status) {
            return new Timing(intent, status, modelCalled, answeredWithoutModel, ms(retrieveNanos), ms(branchesNanos),
                branchReads, ms(modelNanos), usage, ms(searchNanos), ms(since(started)), confirm);
        }

        private static Long ms(Long nanos) { return nanos == null ? null : Math.max(0, nanos) / 1_000_000; }
        private static long ms(long nanos) { return Math.max(0, nanos) / 1_000_000; }
    }
}
