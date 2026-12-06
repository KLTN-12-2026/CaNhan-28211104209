package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiDiagnostics;
import com.carrental.modules.ai.AiProviderCapacity;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** L5: per-day counts of what the assistant could not answer; outcome counts and entry IDs only. */
class ChatGapsTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final KnowledgeRetriever RETRIEVER = new KnowledgeRetriever(KB);
    final AtomicReference<String> content = new AtomicReference<>();
    final Actor renter = new Actor("u1", "USER", "Renter");
    /** 2026-11-15T16:59Z is 23:59 on 15/11 in Vietnam; the clock can be moved forward. */
    final MovableClock clock = new MovableClock(Instant.parse("2026-11-15T16:59:00Z"));
    ChatGaps gaps;
    HttpServer stub;
    ChatService service;

    static final class MovableClock extends Clock {
        Instant now;
        MovableClock(Instant now) { this.now = now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }

    @BeforeEach
    void start() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = JSON.writeValueAsBytes(Map.of("model", "qwen3:8b", "done", true, "done_reason", "stop",
                "message", Map.of("role", "assistant", "content", content.get())));
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        stub.start();
        var model = new QwenChatModel(JSON, URI.create("http://127.0.0.1:" + stub.getAddress().getPort() + "/api/chat"),
            Duration.ofSeconds(10), "qwen3:8b", new AiProviderCapacity(), new AiDiagnostics());
        var beans = new StaticListableBeanFactory();
        beans.addBean("qwenChat", model);
        gaps = new ChatGaps(clock);
        service = new ChatService(KB, RETRIEVER, new ChatPromptBuilder(KB), beans.getBeanProvider(QwenChatModel.class),
            new AiDailyQuota(6, "10008888", true, Clock.systemUTC()), null, new ChatTimings(), gaps);
    }

    @AfterEach
    void stop() { stub.stop(0); }

    void modelSays(String intent, String reply, String... citations) throws Exception {
        content.set(JSON.writeValueAsString(Map.of("intent", intent, "reply", reply, "citations", List.of(citations))));
    }

    ChatService.Answer ask(String message, String choice) {
        return service.answer(renter, message, List.of(), null, choice, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    @Test
    void eachOutcomeIsCountedOnceAndSuggestionsByEntryId() throws Exception {
        modelSays("ANSWER", KB.find("K-C01").orElseThrow().answer(), "K-C01");
        ask("Thuê xe cần giấy tờ gì?", null);                                     // answered
        modelSays("ANSWER", KB.fallbackReply());
        var none = ask("Đổi xe giữa chuyến được không?", null);                     // no information, with suggestions
        assertFalse(none.options().isEmpty());
        modelSays("OUT_OF_SCOPE", KB.find("K-G01").orElseThrow().answer());
        ask("Thời tiết Đà Nẵng hôm nay thế nào?", null);                            // refused
        ask("Xin chào", null);                                                      // asked back: no main idea
        ask("Hủy đơn?", null);                                                      // asked back: ambiguous
        ask("Có phải đặt cọc không?", "K-B07");                                     // chosen suggestion
        modelSays("ANSWER", KB.find("K-C01").orElseThrow().answer(), "K-C01");
        ask("Thuê xe cần giấy tờ gì? Có giao xe tận nhà không?", null);              // answered + multi-question
        // Negative: refused input and provider errors are not answers and are not counted.
        assertThrows(DomainException.class, () -> ask("Gọi mình 0901234567", null));
        content.set("không phải JSON");
        assertThrows(RuntimeException.class, () -> ask("Thuê xe cần giấy tờ gì?", null));

        var report = gaps.report();
        assertEquals(1, report.days().size());
        var day = report.days().get(0);
        assertEquals(LocalDate.of(2026, 11, 15), day.date(), "the Vietnam day, not the UTC one");
        assertEquals(7, day.questions());
        assertEquals(2, day.answered());
        assertEquals(1, day.noInformation());
        assertEquals(1, day.outOfScope());
        assertEquals(2, day.askedBack());
        assertEquals(1, day.askedBackNoMainIdea());
        assertEquals(1, day.askedBackAmbiguous());
        assertEquals(1, day.chosen());
        assertEquals(1, day.multiQuestion());
        assertEquals(day.questions(), day.answered() + day.chosen() + day.noInformation() + day.outOfScope() + day.askedBack(),
            "every question is in exactly one outcome");
        var offered = none.options().stream().map(ChatService.Option::id).toList();
        assertEquals(offered, List.copyOf(day.suggestedEntries().keySet()).stream().filter(offered::contains).toList());
        offered.forEach(id -> assertEquals(1, day.suggestedEntries().get(id)));
        assertEquals(offered.size(), day.suggestedEntries().size(), "only entries offered with 'no information'");
        assertEquals(Instant.parse("2026-11-15T16:59:00Z"), report.since());
    }

    @Test
    void daysAreSplitAtVietnamMidnightNewestFirstAndOnlySevenAreKept() {
        ask("Xin chào", null);
        clock.now = Instant.parse("2026-11-15T17:00:00Z"); // 00:00 on 16/11 in Vietnam
        ask("Xin chào", null);
        ask("Xin chào", null);
        var report = gaps.report();
        assertEquals(List.of(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 15)),
            report.days().stream().map(ChatGaps.Day::date).toList());
        assertEquals(List.of(2, 1), report.days().stream().map(ChatGaps.Day::questions).toList());

        for (int i = 1; i <= 8; i++) {
            clock.now = clock.now.plus(Duration.ofDays(1));
            ask("Xin chào", null);
        }
        var kept = gaps.report().days();
        assertEquals(ChatGaps.DAYS, kept.size());
        assertEquals(LocalDate.of(2026, 11, 24), kept.get(0).date());
        assertEquals(LocalDate.of(2026, 11, 18), kept.get(kept.size() - 1).date());
    }

    /** A counted request without the chat service: an asked-back greeting. */
    static ChatService.Answer greeting() {
        return new ChatService.Answer("CLARIFY", "x", List.of(), "v", List.of(ChatService.Guard.NO_MAIN_IDEA));
    }

    static List<LocalDate> dates(ChatGaps.Report r) { return r.days().stream().map(ChatGaps.Day::date).toList(); }

    @Test
    void m1F2OldDaysGoOnReadEvenWithoutAnyNewQuestion() {
        // The acceptance probe: a question on 01/11, nothing after, the report read on 17/11.
        clock.now = Instant.parse("2026-11-01T03:00:00Z");
        gaps.record(greeting(), KB.fallbackReply());
        clock.now = Instant.parse("2026-11-17T03:00:00Z");
        assertEquals(List.of(), gaps.report().days(), "01/11 is outside 11–17/11");
        gaps.record(greeting(), KB.fallbackReply());
        assertEquals(List.of(LocalDate.of(2026, 11, 17)), dates(gaps.report()), "and does not come back after a new question");
    }

    @Test
    void m1F2TheWindowIsTodayAndTheSixDaysBeforeWithEmptyDaysCounted() {
        // Questions on 10/11, 11/11 and 14/11 (12–13/11 empty), Vietnam noon each.
        for (int d : new int[] {10, 11, 14}) {
            clock.now = Instant.parse(String.format("2026-11-%02dT05:00:00Z", d));
            gaps.record(greeting(), KB.fallbackReply());
        }
        clock.now = Instant.parse("2026-11-16T05:00:00Z"); // window 10–16/11: day 7 is 10/11
        assertEquals(List.of(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 10)),
            dates(gaps.report()), "empty days take a place in the window but are not listed");
        clock.now = Instant.parse("2026-11-17T05:00:00Z"); // window 11–17/11: 10/11 is day 8
        assertEquals(List.of(LocalDate.of(2026, 11, 14), LocalDate.of(2026, 11, 11)), dates(gaps.report()));
        // Day 8 is also dropped by a write, not only by a read.
        var other = new ChatGaps(clock);
        clock.now = Instant.parse("2026-11-10T05:00:00Z");
        other.record(greeting(), KB.fallbackReply());
        clock.now = Instant.parse("2026-11-17T05:00:00Z");
        other.record(greeting(), KB.fallbackReply());
        assertEquals(List.of(LocalDate.of(2026, 11, 17)), dates(other.report()));
    }

    @Test
    void m1F2TheOldestDayLeavesExactlyAtVietnamMidnight() {
        clock.now = Instant.parse("2026-11-11T02:00:00Z"); // 09:00 on 11/11 in Vietnam
        gaps.record(greeting(), KB.fallbackReply());
        clock.now = Instant.parse("2026-11-17T16:59:59Z"); // 23:59:59 on 17/11: 11/11 is still day 7
        assertEquals(List.of(LocalDate.of(2026, 11, 11)), dates(gaps.report()));
        clock.now = Instant.parse("2026-11-17T17:00:00Z"); // 00:00 on 18/11 in Vietnam (still 17/11 in UTC)
        assertEquals(List.of(), gaps.report().days());
    }

    @Test
    void m1F2ConcurrentWritesAreAllCountedAndEveryQuestionHasOneOutcome() throws Exception {
        clock.now = Instant.parse("2026-11-18T05:00:00Z");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        var none = new ChatService.Answer("ANSWER", KB.fallbackReply(), List.of(), "v", List.of());
        try {
            var jobs = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int t = 0; t < 8; t++) {
                boolean even = t % 2 == 0;
                jobs.add(pool.submit(() -> {
                    for (int i = 0; i < 500; i++) {
                        gaps.record(even ? greeting() : none, KB.fallbackReply());
                        gaps.report();
                    }
                }));
            }
            for (var j : jobs) j.get();
        } finally {
            pool.shutdownNow();
        }
        var day = gaps.report().days().get(0);
        assertEquals(4000, day.questions());
        assertEquals(2000, day.askedBack());
        assertEquals(2000, day.noInformation());
        assertEquals(day.questions(), day.answered() + day.chosen() + day.noInformation() + day.outOfScope() + day.askedBack());
    }

    @Test
    void theReportHoldsNoQuestionTextAndNoAccount() throws Exception {
        modelSays("ANSWER", KB.fallbackReply());
        ask("Xin chào bạn, mình tên Lan", null);
        ask("Đổi xe giữa chuyến được không?", null);
        assertEquals(2, gaps.report().days().get(0).noInformation());
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(gaps.report());
        for (String content : List.of("Lan", "Xin chào", "Đổi xe", "u1", "Renter", KB.fallbackReply()))
            assertFalse(json.contains(content), content);
    }
}
