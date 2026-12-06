package com.carrental.modules.ai.chat;

import com.carrental.security.Actor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** L5: per-day counts of questions the assistant could not answer, for admins. No question text, no accounts. */
@RestController
@RequestMapping("/api/v1/admin/ai/chat-gaps")
public class ChatGapsController {
    private final ChatGaps gaps;

    public ChatGapsController(ChatGaps gaps) { this.gaps = gaps; }

    @GetMapping
    public ChatGaps.Report read(@AuthenticationPrincipal Actor actor) {
        actor.require("ADMIN");
        return gaps.report();
    }
}
