package com.carrental.modules.ai.itinerary.controller;

import com.carrental.modules.ai.AiRequestDeadline;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewRequest;
import com.carrental.modules.ai.itinerary.dto.ItineraryPreviewResponse;
import com.carrental.modules.ai.itinerary.service.GeminiItineraryExplainer;
import com.carrental.modules.ai.itinerary.service.ItineraryPreviewService;
import com.carrental.security.Actor;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ai/itineraries/preview")
public class ItineraryPreviewController {
    private final ItineraryPreviewService service;
    private final GeminiItineraryExplainer explainer;

    public ItineraryPreviewController(ItineraryPreviewService service, GeminiItineraryExplainer explainer) {
        this.service = service;
        this.explainer = explainer;
    }

    /** G4: the backend computes and checks the plan first; Gemini then only words a VALIDATED result. */
    @PostMapping
    public ItineraryPreviewResponse preview(
            @AuthenticationPrincipal Actor actor,
            @Valid @RequestBody ItineraryPreviewRequest request) {
        var deadline = AiRequestDeadline.start(AiRequestDeadline.Operation.ITINERARY_PREVIEW);
        return explainer.explain(service.preview(actor, request, deadline), deadline);
    }
}
