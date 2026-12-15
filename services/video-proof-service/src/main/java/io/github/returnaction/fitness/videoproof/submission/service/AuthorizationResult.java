package io.github.returnaction.fitness.videoproof.submission.service;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** Состояние после commit. Поля передачи заполняются только для созданной передачи. */
public record AuthorizationResult(
    CaptureAttemptState state,
    UUID submissionId,
    String submissionStatus,
    Instant uploadStartedAt,
    Instant uploadDeadlineAt
) {
}
