package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** Сохранённые условия запуска и текущее состояние при повторе. */
public record CreateCaptureAttemptResponse(
    UUID attemptId,
    CaptureAttemptState state,
    Instant taskDeadlineAt,
    Instant serverTime,
    Instant cameraStartDeadlineAt,
    CaptureSettings captureSettings
) {
}
