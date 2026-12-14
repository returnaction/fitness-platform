package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import java.time.Instant;
import java.util.UUID;

/** Результат принятого подтверждения INITIAL. */
public record CompletePromptResponse(
    UUID attemptId,
    UUID promptId,
    CapturePromptPhase phase,
    Instant completedAt,
    Instant serverTime
) {
}
