package com.carrental.modules.ai.chat;

import static org.junit.jupiter.api.Assertions.*;

import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.modules.ai.knowledge.KnowledgeRetriever;
import com.carrental.security.Actor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * RT-P1-CONFIRM3: when the second look (N2) gets no usable verdict, the customer still gets the approved "no
 * information" reply and the allowance is spent as before, but the trace and the timing log say the provider failed
 * (CONFIRM_UNAVAILABLE, confirm=UNAVAILABLE:&lt;cause&gt;) instead of looking like the model's own "khong".
 */
@ExtendWith(OutputCaptureExtension.class)
class ChatConfirmUnavailableTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final KnowledgeBase KB = new KnowledgeBase(JSON);
    /** A policy question that cites K-E02 loosely, so the answer needs the second look (see ChatClarifyTest). */
    static final String QUESTION = "Đơn của tôi đã xác nhận rồi thì hủy có mất phí không?";
    record Step(int status, String content) {}
    final Deque<Step> steps = new ArrayDeque<>();
    final AtomicInteger modelCalls = new AtomicInteger();
    final Actor renter = new Actor("u1", "USER", "Renter");
    final ChatTimings timings = new ChatTimings(true);
    AiDailyQuota quota;
    ChatService service;

    @BeforeEach
    void start() throws Exception {
        var model = new ScriptedChatModel(call -> {
            modelCalls.incrementAndGet();
            var step = steps.isEmpty() ? new Step(500, "{}") : steps.poll();
            return new ScriptedChatModel.Response(step.status(), step.content());
        });
        var beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        quota = new AiDailyQuota(10, "10008888", true, Clock.systemUTC());
        service = new ChatService(KB, new KnowledgeRetriever(KB), new ChatPromptBuilder(KB),
            beans.getBeanProvider(ChatModel.class), quota, null, timings);
    }

    void draftThen(int confirmStatus, String confirmContent) throws Exception {
        steps.add(new Step(200, JSON.writeValueAsString(Map.of("intent", "ANSWER",
            "reply", KB.find("K-E02").orElseThrow().answer(), "citations", List.of("K-E02")))));
        steps.add(new Step(confirmStatus, confirmContent));
    }

    ChatService.Answer ask() {
        return service.answer(renter, QUESTION, List.of(), null, AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
    }

    int remaining() { return quota.status(renter).remaining(); }

    @Test
    void aProviderFailureOnTheSecondLookIsRecordedAsUnavailable(CapturedOutput output) throws Exception {
        draftThen(500, "{}");
        var a = ask();
        assertEquals(2, modelCalls.get(), "the draft and the second look");
        assertEquals("ANSWER", a.intent());
        assertEquals(KB.fallbackReply(), a.reply(), "the customer gets the approved fallback, as before");
        assertEquals(List.of(), a.citations());
        assertTrue(a.guards().contains(ChatService.Guard.NOT_CONFIRMED), a.guards().toString());
        assertTrue(a.guards().contains(ChatService.Guard.CONFIRM_UNAVAILABLE), a.guards().toString());
        assertEquals(9, remaining(), "one question, one allowance, unchanged by this turn");
        var trace = timings.recentTraces().get(0);
        assertEquals("UNAVAILABLE:PROVIDER_HTTP", trace.confirm());
        assertTrue(trace.guards().contains("CONFIRM_UNAVAILABLE"));
        assertEquals("UNAVAILABLE:PROVIDER_HTTP", timings.recent().get(0).confirm());
        assertTrue(output.getOut().contains("confirm=UNAVAILABLE:PROVIDER_HTTP"), "the timing log names the cause");
        assertFalse(output.getOut().contains(QUESTION), "the log holds no content");
    }

    @Test
    void aVerdictOfTheWrongShapeIsUnavailableToo() throws Exception {
        draftThen(200, "{\"y_chinh\":\"phí hủy\",\"kq\":\"có lẽ\"}");
        var a = ask();
        assertEquals(KB.fallbackReply(), a.reply());
        assertTrue(a.guards().contains(ChatService.Guard.CONFIRM_UNAVAILABLE));
        assertEquals("UNAVAILABLE:SCHEMA_INVALID", timings.recentTraces().get(0).confirm());
    }

    @Test
    void aValidNoIsTheModelsOwnRejectionWithoutTheUnavailableGuard() throws Exception {
        draftThen(200, "{\"y_chinh\":\"phí hủy\",\"kq\":\"khong\"}");
        var a = ask();
        assertEquals(KB.fallbackReply(), a.reply());
        assertTrue(a.guards().contains(ChatService.Guard.NOT_CONFIRMED));
        assertFalse(a.guards().contains(ChatService.Guard.CONFIRM_UNAVAILABLE), a.guards().toString());
        assertEquals("REJECTED", timings.recentTraces().get(0).confirm());
        assertEquals(9, remaining());
    }

    @Test
    void aValidYesKeepsTheApprovedAnswer() throws Exception {
        draftThen(200, "{\"y_chinh\":\"phí hủy\",\"kq\":\"co\"}");
        var a = ask();
        assertEquals(List.of("K-E02"), a.citations(), a.guards().toString());
        assertFalse(a.guards().contains(ChatService.Guard.NOT_CONFIRMED));
        assertFalse(a.guards().contains(ChatService.Guard.CONFIRM_UNAVAILABLE));
        assertEquals("CONFIRMED", timings.recentTraces().get(0).confirm());
        assertEquals(9, remaining());
    }

    @Test
    void aGroundedAnswerNeedsNoSecondLookAndRecordsNone() throws Exception {
        steps.add(new Step(200, JSON.writeValueAsString(Map.of("intent", "ANSWER",
            "reply", "x", "citations", List.of("K-B04")))));
        service.answer(renter, "Đơn chờ xác nhận được giữ bao lâu?", List.of(), null,
            AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT));
        assertEquals(1, modelCalls.get());
        assertNull(timings.recentTraces().get(0).confirm());
        assertNull(timings.recent().get(0).confirm());
    }
}
