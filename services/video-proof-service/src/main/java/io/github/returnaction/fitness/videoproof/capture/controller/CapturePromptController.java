package io.github.returnaction.fitness.videoproof.capture.controller;

import io.github.returnaction.fitness.videoproof.capture.dto.CompletePromptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.FinalPromptResponse;
import io.github.returnaction.fitness.videoproof.capture.dto.SignedCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.service.CapturePromptService;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Принимает подтверждение первого действия и запрос финальной подсказки. */
@RestController
@RequestMapping("/api/v1/video-proof/capture-attempts/{attemptId}")
@RequiredArgsConstructor
public class CapturePromptController {
    private final CapturePromptService service;

    /** Возвращает время первого успешного подтверждения после фиксации транзакции. */
    @PostMapping(value = "/prompts/{promptId}/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CompletePromptResponse> completePrompt(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId, @PathVariable UUID promptId,
        @Valid @RequestBody SignedCaptureRequest request) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.completeInitialPrompt(userId, attemptId, promptId, request.signature()));
    }

    /** Возвращает назначенное действие, в том числе при потере первого ответа. */
    @PostMapping(value = "/final-prompt", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<FinalPromptResponse> issueFinalPrompt(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId,
        @Valid @RequestBody SignedCaptureRequest request) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.issueFinalPrompt(userId, attemptId, request.signature()));
    }
}
