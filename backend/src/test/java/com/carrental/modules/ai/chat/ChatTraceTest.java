package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.carrental.security.Actor;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * R1 (AI-LIVE-DIAG): the opt-in trace says which layer decided an answer — the IDs offered in the prompt, the model's
 * own label and IDs, the guards that changed them — so an evaluation can tell retrieval, the model's choice and the
 * backend checks apart. It never holds the question, the reply or who asked, and never reaches the log.
 */
@ExtendWith(OutputCaptureExtension.class)
class ChatTraceTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    static final String QUESTION = "Đơn chờ xác nhận được giữ bao lâu?";
    final AtomicReference<String> content = new AtomicReference<>();
    final AtomicInteger modelCalls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    ScriptedChatModel model;

    @BeforeEach
    void start() throws Exception {
        model = new ScriptedChatModel(call -> {
            modelCalls.incrementAndGet();
            return new ScriptedChatModel.Response(200, content.get());
        });
    }

    ChatService service(ChatTimings timings) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        return new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB), beans.getBeanProvider(ChatModel.class),
            new AiDailyQuota(100, "10008888", true, Clock.systemUTC()), null, timings);
    }

    void modelSays(String intent, String reply, List<String> citations) throws Exception {
        content.set(JSON.writeValueAsString(Map.of("intent", intent, "reply", reply, "citations", citations)));
    }

    ChatTimings.Trace traced(String message) {
        var timings = new ChatTimings(true);
        service(timings).answer(renter, message, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
        assertEquals(1, timings.recentTraces().size(), "one trace per question");
        return timings.recentTraces().get(0);
    }

    static String refusal(String id) { return KB.find(id).orElseThrow().answer(); }

    @Test
    void offByDefaultTheTimingIsKeptButNoTrace() throws Exception {
        modelSays("ANSWER", "x", List.of("K-B04"));
        var timings = new ChatTimings();
        assertFalse(timings.traceEnabled());
        service(timings).answer(renter, QUESTION, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
        assertEquals(1, timings.recent().size());
        assertEquals(List.of(), timings.recentTraces());
    }

    @Test
    void aGroundedAnswerShowsTheOfferedAndChosenEntryWithNoGuard() throws Exception {
        modelSays("ANSWER", "x", List.of("K-B04"));
        var t = traced(QUESTION);
        assertEquals("ANSWER", t.intent());
        assertEquals("ANSWER", t.draftIntent());
        assertEquals(List.of("K-B04"), t.draftCitations());
        assertEquals("K-B04", t.passageIds().get(0), "the right entry was offered first");
        assertEquals(List.of(), t.guards());
        assertEquals("full", t.asked());
    }

    @Test
    void theModelCitingTheRightEntryButSayingNoInformationIsTheModelsChoice() throws Exception {
        modelSays("ANSWER", KB.fallbackReply(), List.of("K-B04"));
        var t = traced("Đơn chờ thanh toán được giữ bao lâu?");
        assertEquals("ANSWER", t.intent());
        assertEquals(List.of("K-B04"), t.draftCitations(), "the model did name the entry");
        assertTrue(t.passageIds().contains("K-B04"));
        assertEquals(List.of("FALLBACK_SOURCES_DROPPED", "SUGGESTIONS_OFFERED"), t.guards());
    }

    @Test
    void anApprovedRefusalLabelledAnAnswerIsRelabelled() throws Exception {
        modelSays("ANSWER", refusal("K-G01"), List.of("K-B04"));
        var t = traced("Đơn chờ thanh toán được giữ bao lâu?");
        assertEquals("OUT_OF_SCOPE", t.intent());
        assertEquals("ANSWER", t.draftIntent());
        assertEquals(List.of("K-B04"), t.draftCitations());
        assertEquals("REFUSAL_RELABELLED", t.guards().get(0));
    }

    @Test
    void anAnswerWithoutSourcesIsUngrounded() throws Exception {
        modelSays("ANSWER", "Đơn được giữ mãi mãi.", List.of());
        var t = traced(QUESTION);
        assertEquals("ANSWER", t.intent());
        assertEquals(List.of(), t.draftCitations());
        assertTrue(t.guards().contains("UNGROUNDED_ANSWER"), t.guards().toString());
    }

    @Test
    void idsNotOfferedAreFlaggedAndAnythingNotShapedLikeAnIdIsNotKept() throws Exception {
        modelSays("ANSWER", "x", List.of("K-Z99", "giữ lâu"));
        var t = traced(QUESTION);
        assertEquals(List.of("K-Z99", ChatTimings.INVALID_ID), t.draftCitations());
        assertTrue(t.guards().contains("UNKNOWN_CITATION"), t.guards().toString());
        assertTrue(t.guards().contains("UNGROUNDED_ANSWER"), t.guards().toString());
        assertFalse(t.toString().contains("giữ lâu"), "model text in a citation slot is not kept");
    }

    @Test
    void anUnknownLabelIsNotKeptEither() {
        // The reply parser already refuses an unknown intent; the trace does not rely on that.
        var clock = new ChatTimings.Clock();
        clock.drafted("giữ lâu", null);
        assertEquals(ChatTimings.INVALID_ID, clock.draftIntent);
        assertEquals(List.of(), clock.draftCitations);
        clock.drafted("OUT_OF_SCOPE", List.of("K-G01"));
        assertEquals("OUT_OF_SCOPE", clock.draftIntent);
        assertEquals(List.of("K-G01"), clock.draftCitations);
    }

    @Test
    void severalQuestionsAreTracedFromTheFirst() throws Exception {
        // AICI-MULTI: every question is answered; the trace keeps the first one's retrieval, and only marks it a part.
        modelSays("ANSWER", "x", List.of("K-C01"));
        var t = traced("Thuê xe cần giấy tờ gì? Đặt cọc bao nhiêu?");
        assertEquals("part1", t.asked());
        assertTrue(t.passageIds().contains("K-C01"), t.passageIds().toString());
        assertTrue(t.guards().contains("MULTI_QUESTION"), t.guards().toString());
    }

    @Test
    void anAnswerWithoutTheModelHasNoDraft() throws Exception {
        modelSays("ANSWER", "x", List.of("K-B04"));
        var t = traced("Xin chào");
        assertEquals(0, modelCalls.get());
        assertEquals("CLARIFY", t.intent());
        assertNull(t.draftIntent());
        assertEquals(List.of(), t.draftCitations());
        assertEquals(List.of("NO_MAIN_IDEA"), t.guards());
    }

    @Test
    void theTraceCarriesNoContentAndNothingOfItIsLogged(CapturedOutput output) throws Exception {
        modelSays("ANSWER", KB.fallbackReply(), List.of("K-B04"));
        var timings = new ChatTimings(true);
        var a = service(timings).answer(renter, QUESTION, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
        var t = timings.recentTraces().get(0);
        String recorded = t.toString() + JSON.writeValueAsString(t);
        for (String c : List.of("giữ bao lâu", a.reply().substring(0, 20), "u1", "Renter"))
            assertFalse(recorded.contains(c), "trace must not carry " + c);
        assertTrue(output.getAll().contains("ai_chat_timing"), "the timing line is still logged");
        for (String c : List.of("K-B04", "FALLBACK_SOURCES_DROPPED", "SUGGESTIONS_OFFERED", "part1"))
            assertFalse(output.getAll().contains(c), "the log must not carry " + c);
        assertFalse(timings.recent().get(0).toString().contains("K-B04"), "the timing record stays without IDs");
    }
}
