package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.AiRequestDeadline;

/** Chat only: criteria parsers and itinerary providers have independent configuration. */
public interface ChatModel {
    QwenChatModel.Reply ask(ChatPromptBuilder.Prompt prompt, AiRequestDeadline deadline, QwenChatModel.SearchHints hints);
    boolean confirms(String question, String answer, AiRequestDeadline deadline);
    String provider();
    String model();
    default String additionalInstructionRules() { return ""; }
    default void checkHistory(java.util.List<ChatPromptBuilder.Turn> history) {}
}
