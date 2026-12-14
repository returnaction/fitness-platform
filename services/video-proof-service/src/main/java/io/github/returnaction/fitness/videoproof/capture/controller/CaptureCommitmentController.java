package io.github.returnaction.fitness.videoproof.capture.controller;

import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentRequest;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentResponse;
import io.github.returnaction.fitness.videoproof.capture.service.CaptureCommitmentService;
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
import org.springframework.web.bind.annotation.RestController;

/** Приём описаний фрагментов владельца попытки. */
@RestController
@RequiredArgsConstructor
public class CaptureCommitmentController {
    private final CaptureCommitmentService service;

    /** Возвращает HTTP 200 и при первом приёме, и при совпадающем повторе. */
    @PostMapping(value = "/api/v1/video-proof/capture-attempts/{attemptId}/commitments",
        consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CaptureCommitmentResponse> acceptCaptureCommitment(
        @AuthenticationPrincipal UUID userId, @PathVariable UUID attemptId,
        @Valid @RequestBody CaptureCommitmentRequest request) {

        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(service.accept(userId, attemptId, request));
    }
}
