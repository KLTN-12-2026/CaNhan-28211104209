package com.carrental.modules.ai.chat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.carrental.modules.ai.AiDailyQuota;
import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.knowledge.KnowledgeBase;
import com.carrental.security.Actor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** KDrive question answering for signed-in renters. The conversation lives in the client; nothing is stored. */
@RestController
@RequestMapping("/api/v1/ai/chat")
public class ChatController {
    public record TurnInput(@NotNull @Pattern(regexp = "user|assistant") String role,
                            @NotBlank @Size(max = ChatPromptBuilder.MAX_HISTORY_TEXT) String text) {}

    public record Request(@NotBlank @Size(max = ChatPromptBuilder.MAX_MESSAGE) String message,
                          @Size(max = 20) List<@NotNull @Valid TurnInput> messages,
                          ChatVehicleSearch.Session criteria,
                          @Pattern(regexp = "K-[A-H][0-9]{2}") String choice) {}

    public record Citation(String id, String title) {}

    public record Response(String intent, String reply, List<Citation> citations, String knowledgeVersion,
                           ChatVehicleSearch.Session criteria, List<String> missing, List<ChatVehicleSearch.Card> cards,
                           List<Citation> options, List<Citation> followUps, Map<String, Object> quota,
                           // P7b: present only on a turn that lists places along a route; other turns keep the earlier fields.
                           @JsonInclude(JsonInclude.Include.NON_NULL) ChatRoutePlaces.View routePlaces,
                           // C-ITIN-CHAT2: present only on a sightseeing answer; prefills the "Lập hành trình" button.
                           @JsonInclude(JsonInclude.Include.NON_NULL) ChatService.ItineraryLink itinerary) {}

    private final ChatService chat;
    private final KnowledgeBase knowledge;
    private final AiDailyQuota quota;

    public ChatController(ChatService chat, KnowledgeBase knowledge, AiDailyQuota quota) {
        this.chat = chat;
        this.knowledge = knowledge;
        this.quota = quota;
    }

    @PostMapping
    public Response ask(@AuthenticationPrincipal Actor actor, @Valid @RequestBody Request request) {
        var deadline = AiRequestDeadline.start(AiRequestDeadline.Operation.CHAT);
        var history = request.messages() == null ? List.<ChatPromptBuilder.Turn>of() : request.messages().stream()
            .map(t -> new ChatPromptBuilder.Turn("user".equals(t.role()) ? ChatPromptBuilder.Role.USER : ChatPromptBuilder.Role.ASSISTANT, t.text()))
            .toList();
        var answer = chat.answer(actor, request.message(), history, request.criteria(), request.choice(), deadline);
        var citations = answer.citations().stream()
            .map(id -> new Citation(id, knowledge.find(id).orElseThrow().questions().get(0))).toList();
        var s = quota.status(actor);
        return new Response(answer.intent(), answer.reply(), citations, answer.knowledgeVersion(),
            answer.criteria(), answer.missing(), answer.cards(),
            answer.options().stream().map(o -> new Citation(o.id(), o.title())).toList(),
            answer.followUps().stream().map(o -> new Citation(o.id(), o.title())).toList(), Map.of(
            "limit", s.limit(), "used", s.used(), "remaining", s.remaining(), "resetAt", s.resetAt().toString(),
            "hotline", Map.of("number", s.hotline(), "sample", s.hotlineSample())), answer.routePlaces(), answer.itinerary());
    }
}
