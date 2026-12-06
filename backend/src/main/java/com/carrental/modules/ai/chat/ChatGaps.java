package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.AiDailyQuota;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * L5: how often the assistant could not answer, counted per Vietnam day so an admin can see where the knowledge falls
 * short. Only outcome counts and knowledge entry IDs are kept — never the question, the reply, the account or the
 * time of a single question. In memory for a window of {@value #DAYS} calendar days ending today (Vietnam); a restart
 * starts again from zero (as the daily question allowance does).
 */
@Component
public class ChatGaps {
    static final int DAYS = 7;

    /** One day's counts. Every question is in exactly one of answered, chosen, noInformation, outOfScope, askedBack. */
    public record Day(LocalDate date, int questions, int answered, int chosen, int noInformation, int outOfScope,
                      int askedBack, int askedBackNoMainIdea, int askedBackAmbiguous, int multiQuestion,
                      Map<String, Integer> suggestedEntries) {}

    public record Report(Instant since, List<Day> days) {}

    private static final class Counts {
        int questions, answered, chosen, noInformation, outOfScope, askedBack, noMainIdea, ambiguous, multiQuestion;
        final TreeMap<String, Integer> suggested = new TreeMap<>();
    }

    private final Clock clock;
    private final Instant since;
    private final TreeMap<LocalDate, Counts> days = new TreeMap<>();

    @Autowired
    public ChatGaps(Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        this.since = clock.instant();
    }

    /** Records one answered request (HTTP 200); {@code fallbackReply} is the approved "no information" wording. */
    public void record(ChatService.Answer answer, String fallbackReply) {
        var guards = answer.guards();
        synchronized (days) {
            var day = today();
            dropBefore(day);
            var c = days.computeIfAbsent(day, d -> new Counts());
            c.questions++;
            if (guards.contains(ChatService.Guard.MULTI_QUESTION)) c.multiQuestion++;
            if (guards.contains(ChatService.Guard.CHOSEN_SUGGESTION)) c.chosen++;
            else if ("CLARIFY".equals(answer.intent())) {
                c.askedBack++;
                if (guards.contains(ChatService.Guard.NO_MAIN_IDEA)) c.noMainIdea++;
                if (guards.contains(ChatService.Guard.AMBIGUOUS_QUESTION)) c.ambiguous++;
            } else if ("OUT_OF_SCOPE".equals(answer.intent())) c.outOfScope++;
            else if ("ANSWER".equals(answer.intent()) && answer.citations().isEmpty() && answer.reply().equals(fallbackReply)) {
                c.noInformation++;
                answer.options().forEach(o -> c.suggested.merge(o.id(), 1, Integer::sum));
            } else c.answered++;
        }
    }

    private LocalDate today() { return LocalDate.now(clock.withZone(AiDailyQuota.VIETNAM)); }

    /**
     * Keeps only the calendar window: {@code today} and the {@value #DAYS}-1 days before it (Vietnam dates), whether or
     * not those days had questions. Called on every write and every read, so old days go even after idle time.
     */
    private void dropBefore(LocalDate today) {
        days.headMap(today.minusDays(DAYS - 1)).clear();
    }

    /** Newest day first; only days inside the window ending today. */
    public Report report() {
        synchronized (days) {
            dropBefore(today());
            var out = new ArrayList<Day>();
            for (var e : days.descendingMap().entrySet()) {
                var c = e.getValue();
                out.add(new Day(e.getKey(), c.questions, c.answered, c.chosen, c.noInformation, c.outOfScope, c.askedBack,
                    c.noMainIdea, c.ambiguous, c.multiQuestion, Collections.unmodifiableMap(new TreeMap<>(c.suggested))));
            }
            return new Report(since, List.copyOf(out));
        }
    }
}
