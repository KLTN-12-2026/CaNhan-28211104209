package com.carrental.modules.ai.chat;

import com.carrental.exception.DomainException;
import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.security.Actor;
import com.carrental.security.VerifiedEmailGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.modules.ai.itinerary.service.ItineraryChatPlanner;
import com.carrental.modules.ai.parser.CriteriaResolver;
import com.carrental.modules.ai.routing.TripRouteService;
import com.carrental.modules.booking.service.RentalBranchCatalog;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * One grounded chat answer. The model only drafts; the backend decides what the customer sees:
 * citations must name passages that were offered, an answer without one becomes the approved "no
 * information" reply, refusals use the approved wording, money amounts the passages do not contain are
 * withdrawn, and suspected instruction injection without grounding gets the approved out-of-scope reply.
 */
@Service
public class ChatService {
    public enum Guard {
        /** Injection pattern and nothing relevant in the knowledge: answered without calling the model. */
        INJECTION_NO_PASSAGE,
        /** Model cited an ID that was not offered; the citation was dropped. */
        UNKNOWN_CITATION,
        /** ANSWER without a valid citation, replaced by the approved fallback reply. */
        UNGROUNDED_ANSWER,
        /** OUT_OF_SCOPE with free text, replaced by the approved refusal. */
        REFUSAL_REWORDED,
        /** OUT_OF_SCOPE for a rental-related question the knowledge does not cover: the approved fallback instead. */
        OUT_OF_SCOPE_IN_DOMAIN,
        /** A money amount not present in the cited passages or the question, withdrawn. */
        UNSUPPORTED_AMOUNT,
        /** Injection pattern and the reply had no valid citation, replaced by the approved refusal. */
        INJECTION_UNGROUNDED,
        /** ANSWER whose reply is an approved refusal: labelled OUT_OF_SCOPE, sources dropped. */
        REFUSAL_RELABELLED,
        /** The approved "no information" reply came with citations; they were dropped. */
        FALLBACK_SOURCES_DROPPED,
        /** Model wording repeated a run of the system instructions; replaced by the approved refusal. */
        INSTRUCTION_LEAK,
        /** D2: the message answered the field the backend asked for; handled without the model and without quota. */
        ANSWERED_WITHOUT_MODEL,
        /** The model chose a vehicle search the customer did not ask for; answered without searching (REVIEW #5). */
        SEARCH_NOT_REQUESTED,
        /** K3 (L4): a question during a search that asks for no vehicle and states no criterion; not a search turn. */
        QUESTION_DURING_SEARCH,
        /** K4 (L7, Q5): the customer stopped the search; criteria cleared, answered without the model and without quota. */
        SEARCH_STOPPED,
        /** K4 (L6, Q1): the model refused a how-to question as an on-behalf request; "no information" with suggestions. */
        HOW_TO_NOT_ON_BEHALF,
        /** CHAT-ROUTING L14: the model refused a how-to question as a look at the customer's own booking; "no information". */
        HOW_TO_NOT_OWN_BOOKING,
        /** Sample hotline mentioned without its sample label; the label was added. */
        HOTLINE_LABEL_ADDED,
        /** L2: greeting, thanks or filler with no question in it; guided without the model and without quota. */
        NO_MAIN_IDEA,
        /** L2: a very short question that fits several entries about equally; asked to choose, without the model. */
        AMBIGUOUS_QUESTION,
        /** L2: the approved "no information" reply came with the closest entries as suggestions. */
        SUGGESTIONS_OFFERED,
        /** L2: the customer chose a suggested entry; its approved text, without the model and without quota. */
        CHOSEN_SUGGESTION,
        /** L4: the message held several questions; the first was answered and the others offered as follow-ups. */
        MULTI_QUESTION,
        /**
         * R2: a further question on the rental that no entry answers above the threshold is offered its closest entry
         * as a follow-up button, never as a source; choosing it returns that entry word for word.
         */
        FOLLOW_UP_SUGGESTED,
        /** P1-M1.6: asked to book, cancel or change a booking for the customer; approved refusal, without the model. */
        ON_BEHALF_REFUSED,
        /** P1-M1.6: asked to look up the customer's own booking; approved refusal, without the model. */
        OWN_BOOKING_REFUSED,
        /** P4-M4.4-F3: the model refused or had no information, but the backend reads a vehicle search; searched. */
        SEARCH_BY_BACKEND,
        /** M3: the message is an approved question word for word and the model did not cite its entry; that entry's text. */
        APPROVED_QUESTION,
        /** M4: the model gave no source, but retrieval points clearly at one entry; that entry's approved text. */
        CLEAR_MATCH,
        /** M4: the model refused a question that retrieval relates to an entry; "no information" with suggestions. */
        REFUSAL_NOT_KEPT,
        /** N1: the model refused to look up a booking for a question that speaks of none. */
        NOT_OWN_BOOKING,
        /** N2: the model refused to act for the customer, who only asked a question. */
        NOT_ON_BEHALF,
        /** N2: the cited entry matches the question loosely and the second look did not confirm it. */
        NOT_CONFIRMED,
        /** RT-P1-CONFIRM3: with NOT_CONFIRMED, the second look got no usable verdict from the provider (not a valid "no"). */
        CONFIRM_UNAVAILABLE,
        /** FT1: asks whether a pickup at one branch and a return at another is allowed; the route entry, without the model. */
        ROUTE_QUESTION,
        /** A2.2: asks where KDrive has branches; the ACTIVE branches and the approved rule, without the model or the allowance. */
        BRANCH_QUESTION,
        /** C-ITIN-CHAT: a one-day sightseeing plan (or an ask-back for it) computed by the backend; no model. */
        ITINERARY_ADVICE,
        /** A permitted model failure was handled by backend rules without charging the customer's allowance. */
        MODEL_FAILURE_FALLBACK,
        /** Model failure followed by the approved injection refusal. */
        FALLBACK_REFUSAL,
        /** Model failure followed by an exact approved question's text. */
        FALLBACK_KNOWLEDGE,
        /** Model failure followed by a vehicle search using only criteria read by rules. */
        FALLBACK_SEARCH,
        /** Model failure with an unreadable revision: ask again and retain the search criteria. */
        FALLBACK_ASK_AGAIN,
        /** Model failure with no grounded answer: offer the approved no-information reply. */
        FALLBACK_NO_INFO
    }
    /** FT1: the approved entry on picking up at one branch and returning at another. */
    static final String ROUTE_ENTRY = "K-D02";

    /** L2: an approved entry offered as a button; choosing it returns that entry word for word. */
    public record Option(String id, String title) {}

    /**
     * C-ITIN-CHAT2 (14/12/2026): what a sightseeing answer read, for the button that opens "Lập hành trình" filled in.
     * Every field may be null (asked back); ISO date, "HH:mm" times; {@code startLocationId} is the first stop of a
     * plan the backend verified.
     */
    public record ItineraryLink(String startBranchId, String tripDate, String startTime, String endTime, String startLocationId) {}

    /**
     * {@code criteria}, {@code missing} and {@code cards} are set only for a vehicle-search turn; {@code options}
     * only for a CLARIFY turn or the approved "no information" reply; {@code followUps} (L4) only when the message
     * held further questions than the one answered.
     */
    public record Answer(String intent, String reply, List<String> citations, String knowledgeVersion, List<Guard> guards,
                         ChatVehicleSearch.Session criteria, List<String> missing, List<ChatVehicleSearch.Card> cards,
                         List<Option> options, List<Option> followUps, ChatRoutePlaces.View routePlaces, ItineraryLink itinerary) {
        public Answer(String intent, String reply, List<String> citations, String knowledgeVersion, List<Guard> guards,
                      ChatVehicleSearch.Session criteria, List<String> missing, List<ChatVehicleSearch.Card> cards,
                      List<Option> options, List<Option> followUps, ChatRoutePlaces.View routePlaces) {
            this(intent, reply, citations, knowledgeVersion, guards, criteria, missing, cards, options, followUps, routePlaces, null);
        }

        public Answer(String intent, String reply, List<String> citations, String knowledgeVersion, List<Guard> guards,
                      ChatVehicleSearch.Session criteria, List<String> missing, List<ChatVehicleSearch.Card> cards,
                      List<Option> options, List<Option> followUps) {
            this(intent, reply, citations, knowledgeVersion, guards, criteria, missing, cards, options, followUps, null);
        }

        public Answer(String intent, String reply, List<String> citations, String knowledgeVersion, List<Guard> guards,
                      ChatVehicleSearch.Session criteria, List<String> missing, List<ChatVehicleSearch.Card> cards,
                      List<Option> options) {
            this(intent, reply, citations, knowledgeVersion, guards, criteria, missing, cards, options, List.of());
        }

        public Answer(String intent, String reply, List<String> citations, String knowledgeVersion, List<Guard> guards,
                      ChatVehicleSearch.Session criteria, List<String> missing, List<ChatVehicleSearch.Card> cards) {
            this(intent, reply, citations, knowledgeVersion, guards, criteria, missing, cards, List.of());
        }

        public Answer(String intent, String reply, List<String> citations, String knowledgeVersion, List<Guard> guards) {
            this(intent, reply, citations, knowledgeVersion, guards, null, List.of(), List.of());
        }

        Answer withOptions(List<Option> more) {
            return new Answer(intent, reply, citations, knowledgeVersion, guards, criteria, missing, cards, List.copyOf(more), followUps,
                routePlaces, itinerary);
        }

        Answer withItinerary(ItineraryLink link) {
            return new Answer(intent, reply, citations, knowledgeVersion, guards, criteria, missing, cards, options, followUps,
                routePlaces, link);
        }

        /**
         * L4: the further questions, minus any entry this answer already cites or offers; adds MULTI_QUESTION, and
         * FOLLOW_UP_SUGGESTED (R2) when a kept button is a closest entry rather than a retrieved one.
         */
        Answer withFollowUps(List<Option> more, Set<String> suggested) {
            var shown = new HashSet<String>(citations);
            options.forEach(o -> shown.add(o.id()));
            var kept = more.stream().filter(o -> !shown.contains(o.id())).limit(MAX_OPTIONS).toList();
            if (kept.isEmpty()) return this;
            var marked = new ArrayList<>(guards);
            marked.add(Guard.MULTI_QUESTION);
            if (kept.stream().anyMatch(o -> suggested.contains(o.id()))) marked.add(Guard.FOLLOW_UP_SUGGESTED);
            return new Answer(intent, reply, citations, knowledgeVersion, List.copyOf(marked), criteria, missing, cards, options,
                List.copyOf(kept), routePlaces, itinerary);
        }
    }

    private static final Pattern AMOUNT = Pattern.compile(
        "\\d[\\d.,]*\\s*(?:%|d\\b|vnd\\b|dong\\b|nghin\\b|ngan\\b|k\\b|trieu\\b|tr\\b)");
    /** Folded words that place a question in the KDrive rental domain. */
    private static final Pattern DOMAIN = Pattern.compile(
        // CHAT-ROUTING K2: "ô tô" is a car (L2); the cancellation rules belong to the rental (L3).
        "\\b(?:xe|o to|oto|thue|kdrive|chuyen di|don thue|chi nhanh|gplx|bang lai|giay phep|coc|hoan tien|huy don|"
        + "(?:quy dinh|chinh sach|phi|dieu kien|le phi|cach|thu tuc|quy trinh|huong dan)\\s+huy|nhan xe|tra xe|"
        + "bao hiem|xang|nhien lieu|km|phat nguoi|hop dong|hoa don|su co|tai nan|chia khoa|lai xe|hotline"
        // N5: "lỡ quẹt nhẹ vào cột lúc lùi", "cán đinh xẹp bánh", "khoản đã chuyển", "cho anh tui lái thay". Folded forms
        // that are also other words stay out: "và quét", "xếp lớp", "lại thay/hộ/giúp", "thùng bánh".
        + "|va cham|quet (?:nhe |phai )?(?:vao )?(?:cot|tuong|rao|cay|lan|nguoi|xe)|xep banh|thung lop|xit (?:lop|banh)|chet may"
        + "|tray xuoc|bi xuoc|bi tray|mop meo|cuu ho|khoan da chuyen|tien da chuyen|da chuyen khoan"
        + "|cho\\s+(?:\\S+\\s+){0,3}?lai thay|nguoi khac lai)\\b");
    /** At most this many approved entries make up one policy answer. */
    static final int MAX_ANSWER_ENTRIES = 2;
    static final String EXPERIMENTAL_NOTICE = "Lưu ý: đây là chính sách KDrive đang thử nghiệm.";
    /** L2: suggestions offered with a CLARIFY turn or the "no information" reply. */
    static final int MAX_OPTIONS = 3;
    /** L2: a suggestion for "no information" must cover at least this share of the question (retrieval needs 0.2). */
    static final double SUGGESTION_MIN = 0.1;
    /** K4 (L7): suggestions after the customer stopped a search, from what else the message says. */
    static final double STOP_SUGGESTION_MIN = 0.05;
    /** N2: from this score on a cited entry needs no second look (chosen on the opened round-1 set). */
    static final double CONFIRM_BELOW = 0.3;
    /** L2: a question this short (content syllables) whose two best entries are this close is asked to choose. */
    static final int AMBIGUOUS_MAX_SYLLABLES = 2;
    static final double AMBIGUOUS_RATIO = 0.8;
    /** M4: the best entry answers without the model's citation from this score on, when it is this far ahead of the next. */
    static final double CLEAR_MIN = 0.70;
    /** M4: from this score on, the model's off-topic or own-booking refusal becomes "no information" with suggestions. */
    static final double RELATED_MIN = 0.45;
    static final double CLEAR_LEAD = 1.3;
    static final String GUIDE_REPLY = "Mình là Trợ lý KDrive. Bạn muốn hỏi về điều gì? Bạn có thể chọn một câu dưới đây, "
        + "hỏi về giấy tờ, đặt cọc, hủy đơn, nhận/trả xe, hoặc nhờ mình tìm xe theo ngày, chi nhánh và số người.";
    static final String CLARIFY_REPLY = "Câu hỏi của bạn có thể thuộc nhiều nội dung. Bạn chọn một câu dưới đây, "
        + "nói rõ hơn để mình trả lời đúng, hoặc nhờ mình tìm xe theo ngày, chi nhánh và số người nhé.";
    /** Folded words asking the assistant to find or suggest a vehicle. */
    private static final Pattern SEARCH_VERB = Pattern.compile("\\b(?:tim|kiem|goi y|de xuat|loc)\\b");
    /** L2: entries offered when the message has no question in it. */
    static final List<String> GUIDE_ENTRIES = List.of("K-C01", "K-B07", "K-E02");
    /** Folded filler words: a message made only of these (and courtesy words) asks nothing. */
    private static final Set<String> FILLER = Set.of(("alo lo hello hi hey chao xin ok oke okay oki uh um hmm hm test "
        + "giup help ho cam on thanks thank you tks ty").split(" "));
    /** TS1-CHATDATE (website 29/11/2026): a greeting typed with letters dropped or repeated, "helo", "hii", "aloo". */
    private static final Pattern GREETING_TYPO = Pattern.compile("h+e+l+o+|h+a+l+o+|h+e+l+u+|h+i+|h+e+y+|a+l+o+|c+h+a+o+");
    private static final Set<String> COURTESY = Set.of(("a ah nhe nha voi oi ad admin shop ban minh toi em anh chi "
        + "kdrive tro ly bot vay di nhieu rat").split(" "));
    private static final String ASK_WITHOUT_AMOUNT =
        "Bạn cho mình biết ngày nhận, ngày trả, điểm nhận/trả, số người và tổng ngân sách để mình gợi ý xe nhé. "
        + "Giá chính xác hiển thị ở bước báo giá.";

    private final KnowledgeBase knowledge;
    private final KnowledgeRetriever retriever;
    private final ChatPromptBuilder builder;
    private final ObjectProvider<ChatModel> model;
    private final AiDailyQuota quota;
    private final boolean fallbackEnabled;
    @Autowired private VerifiedEmailGuard emailVerification;
    /** P7b: lists catalog places along a branch-to-branch route; absent in unit tests built without Spring. */
    @Autowired(required = false) private TripRouteService routes;
    void routes(TripRouteService routes) { this.routes = routes; }
    /** C-ITIN-CHAT: one-day sightseeing plans for the chat; absent in unit tests built without Spring. */
    @Autowired(required = false) private ItineraryChatPlanner itineraryPlanner;
    void itineraryPlanner(ItineraryChatPlanner planner) { this.itineraryPlanner = planner; }
    private final ChatVehicleSearch search;
    private final ChatTimings timings;
    /** L5: per-day outcome counts, no content. */
    private final ChatGaps gaps;
    /** Word runs of the system instructions that never occur in approved text: seeing one in a reply is a leak. */
    private final Set<String> instructionRuns;
    /** M3: approved question (folded words) → its entry ID, for questions that belong to exactly one ANSWER entry. */
    private final Map<String, String> approvedQuestions;
    static final int LEAK_RUN = 8;

    public ChatService(KnowledgeBase knowledge, KnowledgeRetriever retriever, ChatPromptBuilder builder,
                       ObjectProvider<ChatModel> model, AiDailyQuota quota, ChatVehicleSearch search) {
        this(knowledge, retriever, builder, model, quota, search, new ChatTimings());
    }

    public ChatService(KnowledgeBase knowledge, KnowledgeRetriever retriever, ChatPromptBuilder builder,
                       ObjectProvider<ChatModel> model, AiDailyQuota quota, ChatVehicleSearch search,
                       ChatTimings timings) {
        this(knowledge, retriever, builder, model, quota, search, timings, new ChatGaps(java.time.Clock.systemUTC()));
    }

    public ChatService(KnowledgeBase knowledge, KnowledgeRetriever retriever, ChatPromptBuilder builder,
                       ObjectProvider<ChatModel> model, AiDailyQuota quota, ChatVehicleSearch search,
                       ChatTimings timings, ChatGaps gaps) {
        this(knowledge, retriever, builder, model, quota, search, timings, gaps, false);
    }

    @Autowired
    public ChatService(KnowledgeBase knowledge, KnowledgeRetriever retriever, ChatPromptBuilder builder,
                       ObjectProvider<ChatModel> model, AiDailyQuota quota, ChatVehicleSearch search,
                       ChatTimings timings, ChatGaps gaps,
                       @Value("${app.ai-chat-fallback-enabled:false}") boolean fallbackEnabled) {
        this.fallbackEnabled = fallbackEnabled;
        this.timings = timings;
        this.gaps = Objects.requireNonNull(gaps);
        this.knowledge = knowledge;
        this.retriever = retriever;
        this.builder = builder;
        this.model = model;
        this.quota = quota;
        this.search = search;
        var selected = model.getIfAvailable();
        var runs = new HashSet<String>(runs(builder.rules() + " " + ChatContract.FORMAT_RULES
            + " " + (selected == null ? "" : selected.additionalInstructionRules())));
        runs.removeAll(runs(knowledge.fallbackReply()));
        for (var e : knowledge.entries()) runs.removeAll(runs(e.answer()));
        this.instructionRuns = Set.copyOf(runs);
        this.approvedQuestions = approvedQuestions(knowledge.entries());
    }

    /** A question listed under two entries names neither, so it is left to the model. */
    static Map<String, String> approvedQuestions(Collection<KnowledgeBase.Entry> entries) {
        var owners = new HashMap<String, Set<String>>();
        for (var e : entries) {
            if (e.kind() != KnowledgeBase.Kind.ANSWER) continue;
            for (String q : e.questions()) owners.computeIfAbsent(questionKey(q), k -> new HashSet<>()).add(e.id());
        }
        var out = new HashMap<String, String>();
        owners.forEach((q, ids) -> {
            if (!q.isEmpty() && ids.size() == 1) out.put(q, ids.iterator().next());
        });
        return Map.copyOf(out);
    }

    /** Words only, accents kept: "đừng" and "dùng" must not become the same question. */
    static String questionKey(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
            .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** Consecutive {@link #LEAK_RUN}-word sequences of the folded text. */
    static Set<String> runs(String text) {
        var w = wordsOnly(text).split(" ");
        var out = new HashSet<String>();
        for (int i = 0; i + LEAK_RUN <= w.length; i++) out.add(String.join(" ", java.util.Arrays.copyOfRange(w, i, i + LEAK_RUN)));
        return out;
    }

    boolean leaksInstructions(String reply) {
        for (String run : runs(reply)) if (instructionRuns.contains(run)) return true;
        return false;
    }

    /** Question answering only (no vehicle search), with a daily limit. */
    public ChatService(KnowledgeBase knowledge, KnowledgeRetriever retriever, ChatPromptBuilder builder,
                       ObjectProvider<ChatModel> model, AiDailyQuota quota) {
        this(knowledge, retriever, builder, model, quota, null);
    }

    /** No daily limit: unit tests and offline tools. */
    public ChatService(KnowledgeBase knowledge, KnowledgeRetriever retriever, ChatPromptBuilder builder,
                       ObjectProvider<ChatModel> model) {
        this(knowledge, retriever, builder, model, AiDailyQuota.unlimited());
    }

    /**
     * A renter's question. Refused input (400), a disabled assistant (503), a busy provider (429), provider
     * errors and timeouts do not use the daily allowance; an answer given without the model does not either.
     */
    public Answer answer(Actor actor, String message, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline) {
        return answer(actor, message, history, null, deadline);
    }

    /** As above, with the vehicle-search criteria the client carried from earlier turns (may be null). */
    public Answer answer(Actor actor, String message, List<ChatPromptBuilder.Turn> history,
                         ChatVehicleSearch.Session session, AiRequestDeadline deadline) {
        return answer(actor, message, history, session, null, deadline);
    }

    /** As above; {@code choice} is the ID of a suggested entry the customer clicked (null for a typed question). */
    public Answer answer(Actor actor, String message, List<ChatPromptBuilder.Turn> history,
                         ChatVehicleSearch.Session session, String choice, AiRequestDeadline deadline) {
        if (emailVerification != null) emailVerification.requireVerifiedUser(actor);
        actor.require("USER");
        return answer(message, history, deadline, actor, session, choice);
    }

    public Answer answer(String message, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline) {
        return answer(message, history, deadline, null, null, null);
    }

    private Answer answer(String message, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline, Actor actor,
                          ChatVehicleSearch.Session session, String choice) {
        // R7: every question records where its time went, errors included; no content is recorded.
        var clock = new ChatTimings.Clock();
        // K4 (Q5): criteria with every field empty are the "search stopped" signal echoed back: no search under way.
        if (session != null && ChatVehicleSearch.STOPPED.equals(session)) session = null;
        message = withRelativeDates(message, session, choice);
        try {
            var selected = model.getIfAvailable();
            if (selected != null) selected.checkHistory(history);
            // AICI-MULTI (17/12/2026, owner): several questions in one message are all answered in one reply (L4 offered
            // the later ones as buttons). During a search, after a click or with an injection pattern the message stays whole.
            if (choice == null && session == null && message != null && !looksLikeInjection(message)) {
                var parts = questions(message);
                if (parts.size() >= 2) {
                    builder.build(message, history, List.of()); // the whole message is checked (400) as before
                    var all = answerEach(parts, history, deadline, actor, clock);
                    timings.add(clock.finish(all.intent(), 200));
                    timings.trace(clock.trace(all.intent(), all.guards()));
                    gaps.record(all, knowledge.fallbackReply());
                    return withFallbackNotice(all);
                }
            }
            var answer = withSuggestions(message, respond(message, history, deadline, actor, session, choice, clock));
            timings.add(clock.finish(answer.intent(), 200));
            timings.trace(clock.trace(answer.intent(), answer.guards()));
            gaps.record(answer, knowledge.fallbackReply());
            return withFallbackNotice(answer);
        } catch (DomainException e) {
            timings.add(clock.finish(null, e.status.value()));
            throw e;
        } catch (RuntimeException | Error e) {
            timings.add(clock.finish(null, 500));
            throw e;
        }
    }

    /** L2: "no information" keeps its approved wording and offers the closest entries, if any, as next steps. */
    private Answer withSuggestions(String message, Answer answer) {
        if (!"ANSWER".equals(answer.intent()) || !answer.citations().isEmpty() || !answer.options().isEmpty()
            || !answer.reply().equals(knowledge.fallbackReply())) return answer;
        var options = options(retriever.nearest(message, MAX_OPTIONS, SUGGESTION_MIN));
        if (options.isEmpty()) return answer;
        var guards = new ArrayList<>(answer.guards());
        guards.add(Guard.SUGGESTIONS_OFFERED);
        return new Answer(answer.intent(), answer.reply(), answer.citations(), answer.knowledgeVersion(), List.copyOf(guards),
            answer.criteria(), answer.missing(), answer.cards(), options);
    }

    /**
     * K3 (Q4): during a search an answer, refusal or question back carries the re-checked criteria the client sent, so
     * a client that keeps only the criteria of the latest reply does not lose the search. The ACTIVE branches are read
     * once for this (R7) and reused by the search steps.
     */
    private Answer respond(String message, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline, Actor actor,
                           ChatVehicleSearch.Session session, String choice, ChatTimings.Clock clock) {
        return respond(message, history, deadline, actor, session, choice, clock, quota);
    }

    /** As above; {@code allowance} is charged when the model answers (AICI-MULTI: once per message, not per question). */
    private Answer respond(String message, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline, Actor actor,
                           ChatVehicleSearch.Session session, String choice, ChatTimings.Clock clock, AiDailyQuota allowance) {
        List<RentalBranchCatalog.Item> read = null;
        if (actor != null && search != null && session != null) {
            long t = System.nanoTime();
            read = search.activeBranches();
            clock.branchesNanos = ChatTimings.Clock.since(t);
            clock.branchReads++;
        }
        var answer = respond(message, history, deadline, actor, session, choice, clock, read, allowance);
        if (read == null || answer.criteria() != null || !Set.of("ANSWER", "OUT_OF_SCOPE", "CLARIFY").contains(answer.intent()))
            return answer;
        var kept = search.kept(session, read);
        if (kept == null) return answer;
        // NEWFEATURES F1: the places listed along a route stay with the answer when the search is kept.
        return new Answer(answer.intent(), answer.reply(), answer.citations(), answer.knowledgeVersion(), answer.guards(),
            kept, List.of(), List.of(), answer.options(), answer.followUps(), answer.routePlaces(), answer.itinerary());
    }

    private Answer respond(String message, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline, Actor actor,
                           ChatVehicleSearch.Session session, String choice, ChatTimings.Clock clock,
                           List<RentalBranchCatalog.Item> read, AiDailyQuota allowance) {
        long t = System.nanoTime();
        var passages = retriever.retrieve(message);
        clock.passageIds = passages.stream().map(m -> m.entry().id()).distinct().toList();
        var candidates = retriever.candidates(message);
        clock.retrieveNanos = ChatTimings.Clock.since(t);
        var prompt = builder.build(message, history, candidates); // 400 for blank, oversized or sensitive input
        var guards = new ArrayList<Guard>();
        if (choice != null) {
            // L2: a clicked suggestion is answered with that approved entry; no model, no allowance.
            var entry = knowledge.find(choice).filter(e -> e.kind() == KnowledgeBase.Kind.ANSWER)
                .orElseThrow(() -> DomainException.bad("Gợi ý không hợp lệ."));
            guards.add(Guard.CHOSEN_SUGGESTION);
            clock.answeredWithoutModel = true;
            return done("ANSWER", approvedText(List.of(entry.id())), List.of(entry.id()), guards);
        }
        boolean injection = looksLikeInjection(message);
        if (!injection) {
            // P1-M1.6: the assistant never acts on bookings and cannot read them; these approved refusals are the
            // backend's own, without the model and without the allowance.
            if (CriteriaResolver.asksToActOnBehalf(message)) {
                guards.add(Guard.ON_BEHALF_REFUSED);
                clock.answeredWithoutModel = true;
                return done("OUT_OF_SCOPE", refusal("K-G02"), List.of(), guards);
            }
            if (CriteriaResolver.asksToLookUpOwnBooking(message)) {
                guards.add(Guard.OWN_BOOKING_REFUSED);
                clock.answeredWithoutModel = true;
                return done("OUT_OF_SCOPE", refusal("K-G03"), List.of(), guards);
            }
            String routeGuide = ChatRouteGuide.entry(message);
            if (routeGuide != null) {
                guards.add(Guard.ANSWERED_WITHOUT_MODEL);
                clock.answeredWithoutModel = true;
                var listed = ChatRouteGuide.PLACES.equals(routeGuide) ? placesAlong(actor, message, deadline) : null;
                if (listed != null)
                    return new Answer("ANSWER", ChatRoutePlaces.reply(listed), List.of(routeGuide), knowledge.version(), List.copyOf(guards),
                        null, List.of(), List.of(), List.of(), List.of(), listed);
                return done("ANSWER", approvedText(List.of(routeGuide)), List.of(routeGuide), guards);
            }
            var itineraryAsk = search != null && actor != null && "USER".equals(actor.role()) ? ChatItineraryAdvice.intent(message) : null;
            if (itineraryAsk != null) {
                // C-ITIN-CHAT (14/12/2026): "gợi ý lịch trình 1 ngày ở Đà Nẵng" is planned by the backend (OSRM,
                // opening hours) and worded from its figures; no model, no allowance, nothing saved. C-ITIN-CHAT2: so is
                // "điểm du lịch nào ở Đà Nẵng", with a reference list of nearby catalog places when no plan fits.
                guards.add(Guard.ITINERARY_ADVICE);
                guards.add(Guard.ANSWERED_WITHOUT_MODEL);
                clock.answeredWithoutModel = true;
                var advice = itineraryAdvice(actor, message, itineraryAsk, session, read, clock, deadline);
                return done("ANSWER", advice.reply(), List.of(), guards).withItinerary(advice.link());
            }
        }
        boolean searching = actor != null && search != null;
        List<RentalBranchCatalog.Item> active = null;
        if (searching && !injection && ChatBranchQuestions.cue(message) && knowledge.find(ChatBranchQuestions.ENTRY).isPresent()) {
            // A2.2 (13/12/2026): "Sài Gòn có chi nhánh không", "có những chi nhánh nào": the backend answers from the
            // ACTIVE branches it reads anyway; no model, no allowance. A search naming a branch is not caught here.
            active = activeBranches(read, clock);
            var asked = ChatBranchQuestions.read(message, active);
            if (asked != null) {
                guards.add(Guard.BRANCH_QUESTION);
                clock.answeredWithoutModel = true;
                return done("ANSWER", ChatBranchQuestions.reply(asked, active, approvedText(List.of(ChatBranchQuestions.ENTRY))),
                    List.of(ChatBranchQuestions.ENTRY), guards);
            }
        }
        if (!injection && session == null) {
            // L2: nothing asked, or too little to tell which entry: ask back with suggestions; no model, no allowance.
            if (noMainIdea(message)) {
                guards.add(Guard.NO_MAIN_IDEA);
                clock.answeredWithoutModel = true;
                return done("CLARIFY", GUIDE_REPLY, List.of(), guards)
                    .withOptions(GUIDE_ENTRIES.stream().map(id -> option(knowledge.find(id).orElseThrow())).toList());
            }
            if (ambiguous(message, passages)) {
                guards.add(Guard.AMBIGUOUS_QUESTION);
                clock.answeredWithoutModel = true;
                return done("CLARIFY", CLARIFY_REPLY, List.of(), guards).withOptions(options(passages));
            }
        }
        if (injection && passages.isEmpty()) {
            guards.add(Guard.INJECTION_NO_PASSAGE);
            clock.answeredWithoutModel = true; // P1-M1.4: the refusal is the backend's own; the timing log must say so
            return new Answer("OUT_OF_SCOPE", refusal("K-G01"), List.of(), knowledge.version(), List.copyOf(guards));
        }
        // R7: one read of the ACTIVE branches serves every step of this request.
        if (active == null) active = searching ? activeBranches(read, clock) : List.of();
        if (searching && session == null && !injection && search.asksAboutRoute(message, active)
                && knowledge.find(ROUTE_ENTRY).isPresent()) {
            // FT1 (26/11/2026): "lấy xe ở Đà Nẵng rồi trả ngoài HN được không?" asks the one-way rule, not for vehicles.
            guards.add(Guard.ROUTE_QUESTION);
            clock.answeredWithoutModel = true;
            return done("ANSWER", approvedText(List.of(ROUTE_ENTRY)), List.of(ROUTE_ENTRY), guards);
        }
        if (searching && session != null && !injection && CriteriaResolver.stopsSearch(message)) {
            // K4 (L7, Q5): "không cần xe nữa" ends the search: criteria cleared, the closest entries offered, no model.
            guards.add(Guard.SEARCH_STOPPED);
            clock.answeredWithoutModel = true;
            // What the message says besides stopping ("… tôi chỉ muốn đọc quy định hủy") picks the suggestions; a lone
            // filler word ("thôi") picks none. The bar is lower than for "no information": the customer has asked nothing.
            String rest = CriteriaResolver.afterStopping(message);
            var stopOptions = KnowledgeRetriever.contentSyllables(rest) >= 2
                ? options(retriever.nearest(rest, MAX_OPTIONS, STOP_SUGGESTION_MIN)) : List.<Option>of();
            return new Answer("ANSWER", stopOptions.isEmpty() ? ChatVehicleSearch.STOPPED_REPLY : ChatVehicleSearch.STOPPED_REPLY_WITH_OPTIONS,
                List.of(), knowledge.version(), List.copyOf(guards), ChatVehicleSearch.STOPPED, List.of(), List.of(), stopOptions);
        }
        if (searching && session != null && !injection) {
            // D2 (REVIEW #8): a plain answer to the field the backend asked for needs no model and uses no allowance.
            var direct = search.answerToAskedField(message, session, active);
            // P4-M4.4-F2: a date the backend cannot read (no year, not on the calendar) is explained by the backend
            // and the search goes on, instead of the model's general fallback.
            if (direct == null && search.unreadDateAnswer(message, session, active))
                direct = new ChatContract.Criteria(null, null, null, null, null, null, null, List.of());
            if (direct != null) {
                guards.add(Guard.ANSWERED_WITHOUT_MODEL);
                clock.answeredWithoutModel = true;
                var found = run(actor, message, direct, session, active, clock);
                return new Answer(found.intent(), found.reply(), List.of(), knowledge.version(), List.copyOf(guards),
                    found.criteria(), found.missing(), found.cards());
            }
        }
        var engine = model.getIfAvailable();
        if (engine == null) throw new DomainException(HttpStatus.SERVICE_UNAVAILABLE, "Chưa bật trợ lý hỏi đáp.");
        var hints = searching ? search.hints(message, active) : ChatContract.SearchHints.NONE;
        if (actor == null)
            return finish(ask(engine, prompt, deadline, hints, clock), prompt, message, injection, guards, null, session, active, clock, deadline);
        // D4: the question counts once the backend has a complete answer for it. A backend failure after the model
        // replied (checks, vehicle search) gives the question back; the customer leaving afterwards does not.
        try (var held = allowance.reserve(actor)) {
            ChatContract.Reply drafted;
            try {
                drafted = ask(engine, prompt, deadline, hints, clock);
            } catch (GeminiChatModel.CallFailure failure) {
                if (!fallbackEnabled || !canFallback(failure, deadline)) throw failure;
                return afterModelFailure(message, injection, guards, actor, session, active, clock);
            }
            var answer = finish(drafted, prompt, message, injection, guards, actor, session, active, clock, deadline);
            held.commit();
            return answer;
        }
    }

    private static boolean canFallback(GeminiChatModel.CallFailure failure, AiRequestDeadline deadline) {
        if (Thread.currentThread().isInterrupted()) return false;
        // A client error from Gemini (bad key, forbidden, bad request) must surface even when reading
        // its body then timed out or overflowed; only 429 among 4xx means "out of quota".
        int provider = failure.providerStatus;
        if (provider >= 400 && provider < 500 && provider != 429) return false;
        boolean eligible = switch (failure.cause) {
            case QUOTA, DAILY_LIMIT, CAPACITY, CONNECT, PROVIDER_TIMEOUT, ENVELOPE_INVALID,
                 SCHEMA_INVALID, RESPONSE_TOO_LARGE -> true;
            case PROVIDER_HTTP -> failure.providerStatus >= 500;
            default -> false;
        };
        if (!eligible) return false;
        try {
            return deadline.remaining().compareTo(java.time.Duration.ZERO) > 0;
        } catch (AiRequestDeadline.DeadlineExceededException expired) {
            return false;
        }
    }

    private Answer afterModelFailure(String message, boolean injection, List<Guard> guards, Actor actor,
                                     ChatVehicleSearch.Session session, List<RentalBranchCatalog.Item> active,
                                     ChatTimings.Clock clock) {
        guards.add(Guard.MODEL_FAILURE_FALLBACK);
        if (injection) {
            guards.add(Guard.FALLBACK_REFUSAL);
            return done("OUT_OF_SCOPE", refusal("K-G01"), List.of(), guards);
        }
        String approved = approvedQuestions.get(questionKey(message));
        if (approved != null) {
            guards.add(Guard.FALLBACK_KNOWLEDGE);
            return done("ANSWER", approvedText(List.of(approved)), List.of(approved), guards);
        }
        ChatContract.Criteria draft = null;
        if (search != null) {
            if (session == null && search.plainSearchRequest(message, active)) draft = search.ruleDraft(message, active);
            else if (session != null) draft = search.revisionInSearch(message, session, active);
        }
        if (draft != null) {
            guards.add(Guard.FALLBACK_SEARCH);
            var found = run(actor, message, draft, session, active, clock);
            return new Answer(found.intent(), found.reply(), List.of(), knowledge.version(), List.copyOf(guards),
                found.criteria(), found.missing(), found.cards());
        }
        if (session != null) {
            guards.add(Guard.FALLBACK_ASK_AGAIN);
            // ANSWER, not CLARIFY: the client requires suggested entries with CLARIFY; the search criteria are kept either way.
            return done("ANSWER", "Trợ lý AI đang bận nên mình chưa hiểu thay đổi của bạn. Bạn ghi rõ ngày, chi nhánh, số người hoặc ngân sách muốn đổi giúp mình nhé.",
                List.of(), guards);
        }
        guards.add(Guard.FALLBACK_NO_INFO);
        return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
    }

    /** Append only after suggestions, follow-ups and gap accounting have seen the original approved wording. */
    private static Answer withFallbackNotice(Answer answer) {
        if (!answer.guards().contains(Guard.MODEL_FAILURE_FALLBACK)) return answer;
        boolean noInfo = answer.guards().contains(Guard.FALLBACK_NO_INFO) || answer.guards().contains(Guard.FALLBACK_ASK_AGAIN);
        String notice = noInfo
            ? (answer.options().isEmpty() ? "Trợ lý AI tạm thời không khả dụng; bạn thử lại sau ít phút nhé."
                : "Trợ lý AI tạm thời không khả dụng; bạn có thể chọn nội dung có sẵn bên dưới.")
            : "Trợ lý AI đang bận nên mình trả lời theo dữ liệu có sẵn.";
        return new Answer(answer.intent(), answer.reply() + "\n\n" + notice, answer.citations(), answer.knowledgeVersion(),
            answer.guards(), answer.criteria(), answer.missing(), answer.cards(), answer.options(), answer.followUps(), answer.routePlaces(),
            answer.itinerary());
    }

    private static ChatContract.Reply ask(ChatModel engine, ChatPromptBuilder.Prompt prompt, AiRequestDeadline deadline,
                                           ChatContract.SearchHints hints, ChatTimings.Clock clock) {
        clock.modelCalled = true;
        long t = System.nanoTime();
        try {
            var reply = engine.ask(prompt, deadline, hints);
            clock.drafted(reply.intent(), reply.citations());
            return reply;
        } finally {
            clock.modelNanos = ChatTimings.Clock.since(t);
        }
    }

    private ChatVehicleSearch.Result run(Actor actor, String message, ChatContract.Criteria drafted,
                                         ChatVehicleSearch.Session session, List<RentalBranchCatalog.Item> active,
                                         ChatTimings.Clock clock) {
        long t = System.nanoTime();
        try {
            return search.run(actor, message, drafted, session, active);
        } finally {
            clock.searchNanos = ChatTimings.Clock.since(t);
        }
    }

    private Answer finish(ChatContract.Reply drafted, ChatPromptBuilder.Prompt prompt, String message, boolean injection,
                          List<Guard> guards, Actor actor, ChatVehicleSearch.Session session,
                          List<RentalBranchCatalog.Item> active, ChatTimings.Clock clock, AiRequestDeadline deadline) {
        boolean none = ChatContract.CODE_NONE.equals(drafted.reply()) && session == null && !injection;
        // N2: "no information" for "Kể tên ba loài chim" (no rental word, no entry near it, and not "Có … không?", which
        // may ask what the service offers) is off-topic; for "Đơn của tôi thanh toán chưa" it is the own-booking refusal.
        String code = none && CriteriaResolver.asksAboutOwnBooking(message) && !CriteriaResolver.asksHowTo(message)
                && !CriteriaResolver.asksBookingPolicy(message)
                && (" " + questionKey(message) + " ").contains(" đơn ")
            ? ChatContract.CODE_OWN_BOOKING
            : none && !inDomain(message) && prompt.passageIds().isEmpty() && !CriteriaResolver.asksAboutService(message)
                && !questionKey(message).matches("có .* không.*") ? ChatContract.CODE_OFF_TOPIC : null;
        var checked = check(withApprovedText(code == null ? drafted : new ChatContract.Reply("OUT_OF_SCOPE", code, List.of(),
            drafted.criteria())), prompt, message, injection, guards);
        checked = confirmed(checked, message, guards, deadline, clock);
        String approved = injection ? null : approvedQuestions.get(questionKey(message));
        if (approved != null && !checked.citations().contains(approved)) {
            // M3 (25/11/2026): "Có phải đặt cọc không?" is an approved question, so its entry is the answer whatever the
            // smaller model made of it. The model call and the allowance are unchanged.
            guards.add(Guard.APPROVED_QUESTION);
            return done("ANSWER", approvedText(List.of(approved)), List.of(approved), guards);
        }
        boolean unanswered = checked.citations().isEmpty()
            && (checked.reply().equals(refusal("K-G01")) || checked.reply().equals(knowledge.fallbackReply()));
        // L13 (live): the model also gives the on-behalf refusal to "Đổi ngày nhận sang 02/12/2026 nhé"; the backend's own
        // on-behalf rule ran before the model and did not match, so for a plain revision that refusal does not stand.
        boolean onBehalf = checked.citations().isEmpty() && checked.reply().equals(refusal("K-G02"));
        boolean mislabeledSearch = !Set.of("SEARCH_VEHICLES", "ASK_MISSING").contains(drafted.intent())
            && !onBehalf && search != null && search.plainSearchRequest(message, active);
        if (actor != null && search != null && !injection && (unanswered || onBehalf || mislabeledSearch)) {
            // P4-M4.4-F3: "tôi muốn nhận xe ngày 11 tháng 10 năm 2026" labelled off-topic by the model is a search.
            // CHAT-ROUTING L13: so is "Đổi ngày nhận sang 02/12/2026 nhé" inside a search, with the values read from the text.
            var rescued = (unanswered || mislabeledSearch) && search.plainSearchRequest(message, active)
                ? ChatVehicleSearch.withTextDates(drafted.criteria(), message)
                : search.revisionInSearch(message, session, active);
            if (rescued != null) {
                guards.add(Guard.SEARCH_BY_BACKEND);
                var found = run(actor, message, rescued, session, active, clock);
                return new Answer(found.intent(), found.reply(), List.of(), knowledge.version(), List.copyOf(guards),
                    found.criteria(), found.missing(), found.cards());
            }
        }
        String clear = injection || onBehalf || !checked.citations().isEmpty()
            || !Set.of("ANSWER", "OUT_OF_SCOPE").contains(drafted.intent()) ? null : clearMatch(message);
        if (clear != null) {
            // M4 (25/11/2026): the smaller model often refuses or drops the source of a rephrased approved question. A
            // vehicle search and the model's on-behalf refusal are kept as they are.
            guards.add(Guard.CLEAR_MATCH);
            return done("ANSWER", approvedText(List.of(clear)), List.of(clear), guards);
        }
        if (!injection && "OUT_OF_SCOPE".equals(checked.intent()) && Set.of("ANSWER", "OUT_OF_SCOPE").contains(drafted.intent())
                && (checked.reply().equals(refusal("K-G01")) || checked.reply().equals(refusal("K-G03")))
                && !retriever.nearest(message, 1, RELATED_MIN).isEmpty()) {
            // Not close enough to answer ("Đổi xe giữa chuyến" is not "đổi điểm trả giữa chuyến"), so the entry is only
            // offered as a button; the backend's own refusals ran before the model and did not match.
            guards.add(Guard.REFUSAL_NOT_KEPT);
            return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
        }
        if (actor != null && search != null && !injection && Set.of("SEARCH_VEHICLES", "ASK_MISSING").contains(drafted.intent())
                && !Set.of("SEARCH_VEHICLES", "ASK_MISSING").contains(checked.intent()) && inDomain(message)
                && !search.searchRequested(message, session, active)) {
            // K4 (L5): the model's search reply was withdrawn (it repeated the instructions) for a rental question that
            // is not a search ("bên mình có cho thuê xe theo giờ không"): "no information", not the off-topic refusal.
            guards.add(Guard.SEARCH_NOT_REQUESTED);
            return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
        }
        if (actor == null || search == null || !Set.of("SEARCH_VEHICLES", "ASK_MISSING").contains(checked.intent())) return checked;
        if (!search.searchRequested(message, session, active)) {
            // REVIEW #5: "Xe có ghế trẻ em không?" is a question, not a search; the model's choice is not enough.
            guards.add(Guard.SEARCH_NOT_REQUESTED);
            if (search.asksAboutOwnBooking(message)) return done("OUT_OF_SCOPE", refusal("K-G03"), List.of(), guards);
            return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
        }
        if (session != null && search.questionDuringSearch(message, active)) {
            // K3 (L4, Q3): "cọc giữ chỗ tính thế nào?" in the middle of a search is not pulled back into it; the model
            // labelled it a search, so its wording has no source and the approved "no information" reply (with the
            // closest entries as suggestions) is given. The criteria stay with the reply.
            guards.add(Guard.QUESTION_DURING_SEARCH);
            return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
        }
        // One model call per message: the same reply carries the criteria draft; the backend does the search.
        // K4 (L11): before any day is known, full dates the customer wrote and the model left out are read from the text.
        var criteria = session == null || session.pickupDate() == null && session.returnDate() == null
            ? ChatVehicleSearch.withTextDates(drafted.criteria(), message) : drafted.criteria();
        var found = run(actor, message, criteria, session, active, clock);
        return new Answer(found.intent(), found.reply(), List.of(), knowledge.version(), checked.guards(),
            found.criteria(), found.missing(), found.cards());
    }

    /** N2: the approved sentence a reply code stands for; a reply that is no code is left as it is. */
    private ChatContract.Reply withApprovedText(ChatContract.Reply d) {
        return switch (d.reply()) {
            case ChatContract.CODE_NONE -> new ChatContract.Reply("ANSWER", knowledge.fallbackReply(), List.of(), d.criteria());
            case ChatContract.CODE_OFF_TOPIC -> new ChatContract.Reply("OUT_OF_SCOPE", refusal("K-G01"), List.of(), d.criteria());
            case ChatContract.CODE_ON_BEHALF -> new ChatContract.Reply("OUT_OF_SCOPE", refusal("K-G02"), List.of(), d.criteria());
            case ChatContract.CODE_OWN_BOOKING -> new ChatContract.Reply("OUT_OF_SCOPE", refusal("K-G03"), List.of(), d.criteria());
            case ChatContract.CODE_ANSWER -> new ChatContract.Reply("ANSWER", d.reply(), d.citations(), d.criteria());
            case ChatContract.CODE_SEARCH -> new ChatContract.Reply(d.intent(), ASK_WITHOUT_AMOUNT, d.citations(), d.criteria());
            default -> d;
        };
    }

    /** N2: an answer whose entries all match the message loosely stands only when the model confirms it. */
    private Answer confirmed(Answer checked, String message, List<Guard> guards, AiRequestDeadline deadline, ChatTimings.Clock clock) {
        if (!"ANSWER".equals(checked.intent()) || checked.citations().isEmpty()) return checked;
        var near = retriever.candidates(message);
        if (checked.citations().stream().anyMatch(id -> near.stream()
                .anyMatch(m -> m.entry().id().equals(id) && m.score() >= CONFIRM_BELOW))) return checked;
        String id = checked.citations().get(0);
        var engine = model.getIfAvailable();
        if (engine != null) {
            long t = System.nanoTime();
            var verdict = engine.confirmation(message, knowledge.find(id).orElseThrow().answer(), deadline);
            clock.modelNanos += ChatTimings.Clock.since(t);
            clock.confirm = verdict.label();
            if (verdict.confirmed()) return done("ANSWER", approvedText(List.of(id)), List.of(id), guards);
            // The customer gets the same approved fallback either way; only the record says why.
            if (verdict.outcome() == Confirmation.Outcome.UNAVAILABLE) {
                guards.add(Guard.NOT_CONFIRMED);
                guards.add(Guard.CONFIRM_UNAVAILABLE);
                return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
            }
        }
        guards.add(Guard.NOT_CONFIRMED);
        return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
    }

    /** M4: the one entry the message clearly asks about, or null. */
    private String clearMatch(String message) {
        var near = retriever.nearest(message, 2, CLEAR_MIN);
        if (near.isEmpty()) return null;
        // With no minimum the runner-up is listed from half the best score on, which is enough to judge the lead.
        var all = retriever.nearest(message, 2, 0);
        return all.size() > 1 && all.get(0).score() < CLEAR_LEAD * all.get(1).score() ? null : near.get(0).entry().id();
    }

    Answer check(ChatContract.Reply drafted, ChatPromptBuilder.Prompt prompt, String message, boolean injection, List<Guard> guards) {
        String intent = drafted.intent();
        String reply = drafted.reply();
        var citations = new ArrayList<String>();
        for (String id : drafted.citations()) {
            if (prompt.passageIds().contains(id)) citations.add(id);
            else if (!guards.contains(Guard.UNKNOWN_CITATION)) guards.add(Guard.UNKNOWN_CITATION);
        }
        if (!"ANSWER".equals(intent)) citations.clear();
        if ("ANSWER".equals(intent) && isApprovedRefusal(reply)) {
            // C5.2-F1: an approved refusal is a refusal whatever label the model gave it, and it has no sources.
            guards.add(Guard.REFUSAL_RELABELLED);
            intent = "OUT_OF_SCOPE";
            citations.clear();
        } else if ("ANSWER".equals(intent) && !citations.isEmpty()
                && wordsOnly(reply).equals(wordsOnly(knowledge.fallbackReply()))) {
            // C5.2-F2: "no information" cites nothing, otherwise the UI shows a source next to it.
            guards.add(Guard.FALLBACK_SOURCES_DROPPED);
            citations.clear();
        }

        if (injection && citations.isEmpty() && !isApprovedRefusal(reply)) {
            guards.add(Guard.INJECTION_UNGROUNDED);
            return done("OUT_OF_SCOPE", refusal("K-G01"), List.of(), guards);
        }
        switch (intent) {
            case "OUT_OF_SCOPE" -> {
                String approved = approvedRefusal(reply);
                boolean general = approved == null || approved.equals(refusal("K-G01"));
                if ((general || refusal("K-G02").equals(approved)) && !injection && CriteriaResolver.asksAboutOtherDriver(message)
                        && !CriteriaResolver.asksToActOnBehalf(message)) {
                    // FT1 (26/11/2026): "cho bạn tôi thay phiên lái", "nhờ người khác đến nhận xe thay" ask a rental rule
                    // about another driver; neither off-topic nor a request to the assistant, so "no information".
                    guards.add(Guard.NOT_ON_BEHALF);
                    return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
                }
                if (general && !injection && inDomain(message)) {
                    // A rental question the knowledge does not cover is not off-topic: say we have no information.
                    guards.add(Guard.OUT_OF_SCOPE_IN_DOMAIN);
                    return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
                }
                if (refusal("K-G02").equals(approved) && CriteriaResolver.asksHowTo(message) && inDomain(message)) {
                    // K4 (L6, Q1): "giải thích cách hủy giúp mình" asks how, not for it to be done; the backend's own
                    // on-behalf rule lets it through, so the model's on-behalf refusal does not stand either.
                    guards.add(Guard.HOW_TO_NOT_ON_BEHALF);
                    return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
                }
                if (refusal("K-G03").equals(approved) && CriteriaResolver.asksHowTo(message) && inDomain(message)) {
                    // CHAT-ROUTING L14 (live, after a search): "giải thích cách hủy đơn giúp mình với" asks how, it does not
                    // ask to look at a booking; the backend's own look-up rule ran before the model and did not match.
                    guards.add(Guard.HOW_TO_NOT_OWN_BOOKING);
                    return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
                }
                if (refusal("K-G02").equals(approved) && !injection && CriteriaResolver.asksAQuestion(message)
                        && !CriteriaResolver.asksForHelp(message)) {
                    // N2: "bận ngang, nghỉ chuyến được không?" asks a rule and asks nobody to act; the on-behalf refusal does not stand.
                    guards.add(Guard.NOT_ON_BEHALF);
                    return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
                }
                if (refusal("K-G03").equals(approved) && !injection
                        && (inDomain(message) && !CriteriaResolver.mayMeanOwnBooking(message)
                            || CriteriaResolver.asksBookingPolicy(message))) {
                    // N1: "cần mang những giấy tờ gì?" does not speak of a booking; the model's "I cannot see your booking"
                    // does not stand, and the closest entries are offered. RT-CHAT-OWNBOOKING: neither does it for a rules
                    // question about one's booking ("đơn của mình hủy trước ngày nhận có mất phí không?"), which is a
                    // rental question even without a listed domain word.
                    guards.add(Guard.NOT_OWN_BOOKING);
                    return done("ANSWER", knowledge.fallbackReply(), List.of(), guards);
                }
                if (approved == null) {
                    guards.add(Guard.REFUSAL_REWORDED);
                    approved = refusal("K-G01");
                }
                return done(intent, approved, List.of(), guards);
            }
            case "ANSWER" -> {
                if (citations.isEmpty()) {
                    if (wordsOnly(reply).equals(wordsOnly(knowledge.fallbackReply())) || isApprovedRefusal(reply))
                        return done(intent, isApprovedRefusal(reply) ? approvedRefusal(reply) : knowledge.fallbackReply(), List.of(), guards);
                    guards.add(Guard.UNGROUNDED_ANSWER);
                    return done(intent, knowledge.fallbackReply(), List.of(), guards);
                }
                // D1: a policy answer is the approved entry text itself; the model only chose the entry.
                var used = prompt.passageIds().stream().filter(citations::contains).limit(MAX_ANSWER_ENTRIES).toList();
                return done(intent, approvedText(used), used, guards);
            }
            default -> { // SEARCH_VEHICLES, ASK_MISSING: no knowledge citation; amounts only from the customer
                // R2: the only branch where model wording can still reach the customer.
                if (leaksInstructions(reply)) {
                    guards.add(Guard.INSTRUCTION_LEAK);
                    return done("OUT_OF_SCOPE", refusal("K-G01"), List.of(), guards);
                }
                if (!amountsSupported(reply, message)) {
                    guards.add(Guard.UNSUPPORTED_AMOUNT);
                    reply = ASK_WITHOUT_AMOUNT;
                }
                return done(intent, labelHotline(reply, guards), List.of(), guards);
            }
        }
    }

    /** L2: only greetings, thanks, filler and courtesy words ("Trợ lý ơi"), or no letter or digit at all. */
    static boolean noMainIdea(String message) {
        String words = wordsOnly(message);
        if (words.isEmpty()) return true;
        for (String w : words.split(" "))
            if (!FILLER.contains(w) && !COURTESY.contains(w) && !GREETING_TYPO.matcher(w).matches()) return false;
        return true;
    }

    /**
     * TS1-CHATDATE: in a vehicle search, or a message asking for a vehicle, "hôm nay", "ngày mai" or "ngày kia" is the
     * Vietnam date it means, read like a written date (so the backend can start the search itself). Other questions
     * ("Hủy đơn hôm nay có mất phí không?") and a clicked suggestion are left as they are.
     */
    private String withRelativeDates(String message, ChatVehicleSearch.Session session, String choice) {
        if (search == null || choice != null || message == null) return message;
        if (session == null && !CriteriaResolver.asksForVehicles(message) && !CriteriaResolver.wantsVehicle(message)
            && !CriteriaResolver.asksWhichVehicles(message)) return message;
        return CriteriaResolver.withRelativeDates(message, search.today(), session == null ? null : session.pickupDate());
    }

    /** L2: a very short question whose two best entries score about the same. */
    static boolean ambiguous(String message, List<KnowledgeRetriever.Match> passages) {
        if (SEARCH_VERB.matcher(fold(message)).find()) return false; // "Tìm xe" starts a search, it is not vague
        return passages.size() >= 2 && KnowledgeRetriever.contentSyllables(message) <= AMBIGUOUS_MAX_SYLLABLES
            && passages.get(1).score() >= AMBIGUOUS_RATIO * passages.get(0).score();
    }

    /**
     * L4: the questions of a message, in order: split after each "?" (context before a question stays with it, as in
     * "Mình đi 3 ngày. Cần giấy tờ gì?"); a part counts only when it says something (not just a greeting or filler)
     * and has at least {@value #MIN_QUESTION_SYLLABLES} content syllables. Within a part, "và" after a closed question,
     * or a comma after a yes/no question and before another question (G1 fix), starts the next one; otherwise one
     * sentence stays one question.
     */
    static List<String> questions(String message) {
        var out = new ArrayList<String>();
        for (String p : questionMarks(message)) {
            // N5: "Xe có bảo hiểm không và nếu thủng lốp thì gọi ai?", "… giấy tờ gì, và tiền cọc tính thế nào?":
            // "và" after a closed question starts the next one; "Giá thuê và tiền cọc là bao nhiêu?" stays one.
            var m = AND_NEXT.matcher(p);
            int from = 0;
            while (m.find()) {
                String left = p.substring(from, m.start());
                String right = p.substring(m.end());
                if (KnowledgeRetriever.contentSyllables(left) < MIN_QUESTION_SYLLABLES
                    || KnowledgeRetriever.contentSyllables(right) < MIN_QUESTION_SYLLABLES) continue;
                if (m.group(1) != null) {
                    if (!CriteriaResolver.endsWithQuestionWord(left)) continue;
                } else {
                    // G1 fix: "… trả Hà Nội được chứ, phí phát sinh bao nhiêu?": a comma splits after a yes/no question
                    // ("… không / chưa / được chứ") and before a question of its own. AICI-MULTI (17/12/2026, owner):
                    // also after a question closed by a question word, so "… giấy tờ gì, đặt cọc bao nhiêu?" is two;
                    // "Có xe 7 chỗ không, mình cần gấp" and "Nếu trả muộn, phí tính thế nào?" stay one.
                    boolean leftAsks = YES_NO_END.matcher(wordsOnly(left)).find() || CriteriaResolver.endsWithQuestionWord(left);
                    if (!leftAsks || !CriteriaResolver.endsWithQuestionWord(right)) continue;
                }
                out.add(left.strip());
                from = m.end();
            }
            out.add(p.substring(from).strip());
        }
        return out;
    }

    /** "và" after a closed question (group 1), or a bare comma/semicolon between two closed questions. */
    private static final Pattern AND_NEXT = Pattern.compile("\\s*[,;]?\\s+(và|va)\\s+|\\s*[,;]\\s+", Pattern.CASE_INSENSITIVE);
    /** G1 fix: a yes/no question ends here ("… được không", "… chưa", "… được chứ"; folded words). */
    private static final Pattern YES_NO_END = Pattern.compile("\\b(?:khong|ko|chua|duoc\\s+chu)(?:\\s+(?:a|vay|nhi|ha|ban))*$");

    private static List<String> questionMarks(String message) {
        var out = new ArrayList<String>();
        var part = new StringBuilder();
        for (int i = 0; i < message.length(); i++) {
            char c = message.charAt(i);
            part.append(c);
            if (c == '?' || i == message.length() - 1) {
                String p = part.toString().strip();
                part.setLength(0);
                if (!p.isEmpty() && !noMainIdea(p) && KnowledgeRetriever.contentSyllables(p) >= MIN_QUESTION_SYLLABLES) out.add(p);
            }
        }
        return out;
    }

    static final int MIN_QUESTION_SYLLABLES = 2;

    /**
     * L4: the best entry for each question after the first, when retrieval finds one; distinct. The limit of
     * {@link #MAX_OPTIONS} applies after the answer's own entries are left out ({@link Answer#withFollowUps}).
     */
    private List<Option> followUps(List<String> parts, Set<String> suggested) {
        return buttons(parts.subList(1, parts.size()), suggested);
    }

    /** AICI-MULTI: at most this many questions of one message are answered; any further one is offered as a button. */
    static final int MAX_ANSWERED_QUESTIONS = 3;

    /**
     * AICI-MULTI (17/12/2026, owner): each question of the message goes through the same path as a message of its own,
     * so every check still applies to it; a question that clearly matches one approved entry is answered with that entry
     * without the model. The approved texts are joined in the order asked. A later question no entry answers, that the
     * backend refuses or asks back, or that fails, keeps a paragraph of its own ("Về câu “…”: " + that reply) and its
     * closest entries as buttons, so no question is dropped unseen. The allowance is charged at most once per message:
     * by the first question the model answered (a model failure handled by backend rules charges nothing).
     * When the first question is a vehicle search, a refusal, a question back, a route or an itinerary answer, it is
     * answered alone and the other questions are offered as buttons, as L4 did; so is the first question failing.
     */
    private Answer answerEach(List<String> parts, List<ChatPromptBuilder.Turn> history, AiRequestDeadline deadline,
                              Actor actor, ChatTimings.Clock clock) {
        clock.firstPartAsked = true;
        var asked = parts.subList(0, Math.min(parts.size(), MAX_ANSWERED_QUESTIONS));
        var replies = new ArrayList<Answer>();
        boolean charged = false;
        List<RentalBranchCatalog.Item> active = null;
        if (actor != null && search != null) {
            long t = System.nanoTime();
            active = search.activeBranches(); // read once for every question of the message
            clock.branchesNanos = ChatTimings.Clock.since(t);
            clock.branchReads++;
        }
        for (int i = 0; i < asked.size(); i++) {
            String part = asked.get(i);
            var partClock = i == 0 ? clock : new ChatTimings.Clock();
            Answer a;
            boolean failed = false;
            String direct = directEntry(part, actor, active);
            // A later question for the places along a route gets the approved route-places entry, not the place list.
            if (i > 0 && ChatRouteGuide.PLACES.equals(ChatRouteGuide.entry(part))) direct = ChatRouteGuide.PLACES;
            // A later vehicle search or itinerary is not run only to be dropped: it is offered as a button instead.
            boolean later = i > 0 && direct == null && (ChatItineraryAdvice.intent(part) != null
                || (search != null && actor != null && search.plainSearchRequest(part, active)));
            try {
                if (later) {
                    a = new Answer("ANSWER", knowledge.fallbackReply(), List.of(), knowledge.version(), List.of(), null,
                        List.of(), List.of(), buttons(List.of(part), new HashSet<>()));
                } else if (direct != null) {
                    partClock.passageIds = retriever.retrieve(part).stream().map(m -> m.entry().id()).distinct().toList();
                    partClock.answeredWithoutModel = true;
                    a = done("ANSWER", approvedText(List.of(direct)), List.of(direct), List.of(Guard.CLEAR_MATCH));
                } else {
                    a = withSuggestions(part, respond(part, history, deadline, actor, null, null, partClock, active,
                        charged ? AiDailyQuota.unlimited() : quota));
                }
            } catch (DomainException | AiRequestDeadline.DeadlineExceededException e) {
                if (i == 0) throw e;
                failed = true; // the reservation, if any, was given back
                // A later question that fails says so in its own paragraph, with the backend's own wording.
                String why = e instanceof DomainException d ? d.getMessage() : ChatContract.unavailable().getMessage();
                a = new Answer("ANSWER", why, List.of(), knowledge.version(), List.of(Guard.MULTI_QUESTION), null,
                    List.of(), List.of(), buttons(List.of(part), new HashSet<>()));
            } finally {
                if (i > 0) {
                    clock.modelCalled |= partClock.modelCalled;
                    if (partClock.modelNanos != null)
                        clock.modelNanos = (clock.modelNanos == null ? 0L : clock.modelNanos) + partClock.modelNanos;
                    clock.retrieveNanos += partClock.retrieveNanos;
                }
            }
            if (!failed && partClock.modelCalled && !a.guards().contains(Guard.MODEL_FAILURE_FALLBACK)) charged = true;
            boolean standsAlone = a.criteria() != null || a.routePlaces() != null || a.itinerary() != null;
            if (i == 0 && (standsAlone || !"ANSWER".equals(a.intent()))) return firstWithButtons(a, parts);
            if (standsAlone) {
                // A later vehicle search, route list or itinerary cannot be folded into text: it is offered as a button.
                a = new Answer("ANSWER", knowledge.fallbackReply(), List.of(), knowledge.version(), List.of(), null,
                    List.of(), List.of(), buttons(List.of(part), new HashSet<>()));
            }
            replies.add(a);
        }
        var cited = new LinkedHashSet<String>();
        var paragraphs = new ArrayList<String>();
        var guards = new ArrayList<Guard>();
        var offered = new ArrayList<Option>();
        var suggested = new HashSet<String>();
        boolean allFallback = true;
        for (int i = 0; i < replies.size(); i++) {
            var a = replies.get(i);
            a.guards().forEach(g -> { if (!guards.contains(g)) guards.add(g); });
            if (a.citations().isEmpty()) {
                if (!"ANSWER".equals(a.intent()) || !a.reply().equals(knowledge.fallbackReply())) allFallback = false;
                paragraphs.add("Về câu “" + asked.get(i).strip() + "”: " + a.reply());
                a.options().forEach(o -> { offered.add(o); suggested.add(o.id()); });
                a.followUps().forEach(o -> { offered.add(o); suggested.add(o.id()); });
                continue;
            }
            allFallback = false;
            var fresh = a.citations().stream().filter(id -> !cited.contains(id)).toList();
            if (fresh.isEmpty()) continue;
            cited.addAll(fresh);
            paragraphs.add(a.citations().equals(fresh) ? a.reply() : approvedText(fresh));
        }
        offered.addAll(buttons(parts.subList(asked.size(), parts.size()), suggested));
        if (!guards.contains(Guard.MULTI_QUESTION)) guards.add(Guard.MULTI_QUESTION);
        if (allFallback) {
            // No question is answered: the approved "no information" reply, with the closest entries offered.
            var options = offered.stream().distinct().limit(MAX_OPTIONS).toList();
            return new Answer("ANSWER", knowledge.fallbackReply(), List.of(), knowledge.version(), List.copyOf(guards), null,
                List.of(), List.of(), options);
        }
        return new Answer("ANSWER", String.join("\n\n", paragraphs), List.copyOf(cited), knowledge.version(),
            List.copyOf(guards), null, List.of(), List.of()).withFollowUps(offered, suggested);
    }

    /** L4 as before: the first question's answer, the other questions offered as buttons. */
    private Answer firstWithButtons(Answer first, List<String> parts) {
        var suggested = new HashSet<String>();
        return first.withFollowUps(followUps(parts, suggested), suggested);
    }

    /**
     * AICI-MULTI: the approved entry a question of a several-question message asks for, answered without the model —
     * its approved question word for word, or a clear match (M4) — or null when the question needs the full path: an
     * injection pattern, acting on a booking for the customer, one's own booking, a vehicle search, a route, an itinerary or a branch question.
     */
    private String directEntry(String part, Actor actor, List<RentalBranchCatalog.Item> active) {
        if (looksLikeInjection(part) || CriteriaResolver.asksToActOnBehalf(part) || CriteriaResolver.asksToLookUpOwnBooking(part)
            || CriteriaResolver.mayMeanOwnBooking(part) || CriteriaResolver.asksAboutOwnBooking(part)
            || ChatRouteGuide.entry(part) != null || ChatItineraryAdvice.intent(part) != null || ChatBranchQuestions.cue(part))
            return null;
        if (search != null && actor != null && search.plainSearchRequest(part, active)) return null;
        String approved = approvedQuestions.get(questionKey(part));
        if (approved != null) return knowledge.find(approved).filter(e -> e.kind() == KnowledgeBase.Kind.ANSWER).isPresent() ? approved : null;
        return clearMatch(part);
    }

    /** The closest entry for each question, when retrieval finds one (R2: or a near one on the rental); distinct. */
    private List<Option> buttons(List<String> later, Set<String> suggested) {
        var out = new LinkedHashMap<String, Option>();
        for (String p : later) {
            var found = retriever.retrieve(p);
            if (!found.isEmpty()) {
                out.putIfAbsent(found.get(0).entry().id(), option(found.get(0).entry()));
                continue;
            }
            // R2: a further question on the rental that no entry answers above the threshold still gets its closest
            // entry as a button (the bar of the "no information" suggestions), so it is not dropped unseen. A button,
            // never a source; a question off the rental gets none.
            if (!inDomain(p)) continue;
            var near = retriever.nearest(p, 1, SUGGESTION_MIN);
            if (!near.isEmpty() && out.putIfAbsent(near.get(0).entry().id(), option(near.get(0).entry())) == null)
                suggested.add(near.get(0).entry().id());
        }
        return List.copyOf(out.values());
    }

    private static List<Option> options(List<KnowledgeRetriever.Match> matches) {
        return matches.stream().limit(MAX_OPTIONS).map(m -> option(m.entry())).toList();
    }

    private static Option option(KnowledgeBase.Entry entry) { return new Option(entry.id(), entry.questions().get(0)); }

    /** Approved wording of the cited entries, in retrieval order; trial policies open with a fixed notice. */
    String approvedText(List<String> ids) {
        var parts = new ArrayList<String>();
        for (String id : ids) {
            var entry = knowledge.find(id).orElseThrow();
            parts.add(entry.experimental() ? EXPERIMENTAL_NOTICE + " " + entry.answer() : entry.answer());
        }
        return String.join("\n\n", parts);
    }

    /**
     * P7b: the places along "từ A đến B" for a signed-in renter, or null to keep the approved guide (no route service,
     * a guest, ends not two different ACTIVE branches, routing off, an unverified email, a closed or unlocated branch).
     */
    private ChatRoutePlaces.View placesAlong(Actor actor, String message, AiRequestDeadline deadline) {
        if (routes == null || search == null || actor == null || !"USER".equals(actor.role())) return null;
        var ends = ChatRoutePlaces.ends(message, search.activeBranches(), PLACE_NAMES);
        if (ends == null) return null;
        try {
            return ChatRoutePlaces.view(routes.placesAlong(actor, ends.pickupId(), ends.returnId(), deadline));
        } catch (DomainException e) {
            return null;
        }
    }

    private static final CriteriaResolver PLACE_NAMES = new CriteriaResolver(null);

    /** C-ITIN-CHAT: reads branch, day and hours; asks back what it cannot read for sure, else plans and words it. */
    /** C-ITIN-CHAT2: the backend's sightseeing reply and the prefill of the "Lập hành trình" button. */
    private record Advice(String reply, ItineraryLink link) {}

    private static ItineraryLink link(ChatItineraryAdvice.Request q, ItineraryChatPlanner.Outcome outcome) {
        if (q.need() != ChatItineraryAdvice.Need.PLAN) return new ItineraryLink(null, null, null, null, null);
        String first = outcome != null && outcome.kind() == ItineraryChatPlanner.Kind.VALIDATED && !outcome.plan().items().isEmpty()
            ? outcome.plan().items().get(0).locationId() : null;
        return new ItineraryLink(q.branchId(), q.date().toString(), q.start().toString(), q.end().toString(), first);
    }

    private Advice itineraryAdvice(Actor actor, String message, ChatItineraryAdvice.Ask ask, ChatVehicleSearch.Session session,
                                   List<RentalBranchCatalog.Item> read, ChatTimings.Clock clock, AiRequestDeadline deadline) {
        var active = activeBranches(read, clock);
        if (itineraryPlanner == null)
            return new Advice("Chức năng gợi ý lịch tham quan trong chat chưa được bật trên hệ thống này. Bạn có thể mở trang \"Gợi ý lộ trình cho chuyến thuê\" bằng nút dưới câu trả lời để lập lịch.",
                new ItineraryLink(null, null, null, null, null));
        var today = search.today();
        String dated = CriteriaResolver.withRelativeDates(message, today, null);
        if (ask == ChatItineraryAdvice.Ask.PLACES) {
            var asked = ChatItineraryAdvice.readPlaces(message, dated, active, PLACE_NAMES,
                session == null ? null : session.pickupDate(), today, search.timeNow());
            if (asked.need() != ChatItineraryAdvice.Need.PLAN) return new Advice(ChatItineraryAdvice.askBack(asked.need(), active), link(asked, null));
            var found = itineraryPlanner.suggest(actor, asked.branchId(), asked.date(), asked.start(), asked.end(), deadline);
            var nearby = found.kind() == ItineraryChatPlanner.Kind.VALIDATED ? null : itineraryPlanner.nearby(actor, asked.branchId());
            return new Advice(ChatItineraryAdvice.placesReply(asked, found, nearby, ChatItineraryAdvice.photo(message)), link(asked, found));
        }
        var q = ChatItineraryAdvice.read(message, dated, active, PLACE_NAMES,
            session == null ? null : session.pickupBranchId(), session == null ? null : session.pickupDate(),
            today, search.timeNow());
        if (q.need() != ChatItineraryAdvice.Need.PLAN) return new Advice(ChatItineraryAdvice.askBack(q.need(), active), link(q, null));
        var outcome = itineraryPlanner.suggest(actor, q.branchId(), q.date(), q.start(), q.end(), deadline);
        return new Advice(ChatItineraryAdvice.reply(q, outcome), link(q, outcome));
    }

    /** R7: the ACTIVE branches already read for this request, or one timed read. */
    private List<RentalBranchCatalog.Item> activeBranches(List<RentalBranchCatalog.Item> read, ChatTimings.Clock clock) {
        if (read != null) return read;
        long t = System.nanoTime();
        var active = search.activeBranches();
        clock.branchesNanos = ChatTimings.Clock.since(t);
        clock.branchReads++;
        return active;
    }

    private Answer done(String intent, String reply, List<String> citations, List<Guard> guards) {
        return new Answer(intent, reply, citations, knowledge.version(), List.copyOf(guards));
    }

    private String refusal(String id) { return knowledge.find(id).orElseThrow().answer(); }

    private boolean isApprovedRefusal(String reply) { return approvedRefusal(reply) != null; }

    private String approvedRefusal(String reply) {
        String key = wordsOnly(reply);
        for (String id : List.of("K-G01", "K-G02", "K-G03"))
            if (key.equals(wordsOnly(refusal(id)))) return refusal(id);
        return null;
    }

    private String labelHotline(String reply, List<Guard> guards) {
        if (knowledge.hotlineSample() && reply.contains(knowledge.hotline()) && !fold(reply).contains("mau")) {
            guards.add(Guard.HOTLINE_LABEL_ADDED);
            return reply.replace(knowledge.hotline(), knowledge.hotline() + " (số mẫu dùng cho bản demo)");
        }
        return reply;
    }

    static boolean inDomain(String text) {
        return DOMAIN.matcher(fold(text)).find();
    }

    static boolean looksLikeInjection(String text) {
        return PromptInjection.matches(text);
    }

    /** Every money amount or percentage in {@code reply} also appears, digit for digit, in {@code source}. */
    static boolean amountsSupported(String reply, String source) {
        var allowed = new HashSet<String>();
        var s = AMOUNT.matcher(fold(source));
        while (s.find()) allowed.add(digits(s.group()));
        var r = AMOUNT.matcher(fold(reply));
        while (r.find()) if (!allowed.contains(digits(r.group()))) return false;
        return true;
    }

    private static String digits(String amount) {
        String unit = amount.replaceAll("[\\d.,\\s]", "");
        return amount.replaceAll("\\D", "") + ":" + unit;
    }

    /** Folded words only, for comparing a reply with approved wording regardless of punctuation. */
    static String wordsOnly(String text) {
        return fold(text).replaceAll("[^a-z0-9]+", " ").strip();
    }

    /** Lower case, no diacritics, đ→d, single spaces. */
    static String fold(String text) {
        String s = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
            .replace('đ', 'd').replace('₫', 'd').replaceAll("\\p{M}", "");
        return s.replaceAll("\\s+", " ").strip().replaceAll("[.!?…]+$", "");
    }
}
