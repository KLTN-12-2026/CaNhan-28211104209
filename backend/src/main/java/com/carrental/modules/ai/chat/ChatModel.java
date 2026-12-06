package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.AiRequestDeadline;

/** Chat only: criteria parsers and itinerary providers have independent configuration. */
public interface ChatModel {
    QwenChatModel.Reply ask(ChatPromptBuilder.Prompt prompt, AiRequestDeadline deadline, QwenChatModel.SearchHints hints);
    boolean confirms(String question, String answer, AiRequestDeadline deadline);
    /**
     * RT-P1-CONFIRM3: the second look with its outcome. A model that only answers yes/no reports a "no" as REJECTED;
     * the Gemini and Qwen adapters tell a provider failure (UNAVAILABLE, with the cause) from a valid "no".
     */
    default Confirmation confirmation(String question, String answer, AiRequestDeadline deadline) {
        return confirms(question, answer, deadline) ? Confirmation.CONFIRMED : Confirmation.REJECTED;
    }
    String provider();
    String model();
    default String additionalInstructionRules() { return ""; }
    default void checkHistory(java.util.List<ChatPromptBuilder.Turn> history) {}
}
