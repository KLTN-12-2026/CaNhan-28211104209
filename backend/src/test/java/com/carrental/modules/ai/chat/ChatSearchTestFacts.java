package com.carrental.modules.ai.chat;

import com.carrental.modules.ai.recommendation.RecommendationModels;
import com.carrental.modules.ai.recommendation.RecommendationService;
import java.time.Instant;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Unit routing fixture; database-backed price/availability assertions live in AiChatSearchHttpTest. */
final class ChatSearchTestFacts {
    private ChatSearchTestFacts() {}
    static void available(RecommendationService service) {
        when(service.recommendChat(any(), any(), anyBoolean())).thenAnswer(call -> {
            RecommendationModels.Request request = call.getArgument(1);
            return new RecommendationModels.Response(request.requestId(), "OK", "unit-routing", request.criteria(),
                List.of(), List.of(new RecommendationModels.Item("test-vehicle", "Routing fixture", 9, "AUTO",
                    3, 1800000, 0, 1800000, 0, List.of())), Instant.parse("2026-11-20T00:00:00Z"), List.of());
        });
    }
}
