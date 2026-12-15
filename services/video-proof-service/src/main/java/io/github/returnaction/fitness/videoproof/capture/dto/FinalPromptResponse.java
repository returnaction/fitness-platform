package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** Назначенное действие FINAL и текущее состояние попытки на момент ответа. */
public record FinalPromptResponse(
    UUID attemptId,
    CaptureAttemptState state,
    Instant serverTime,
    CapturePromptResponse prompt
) {
}
