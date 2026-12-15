package io.github.returnaction.fitness.videoproof.submission.service;

import java.time.Instant;
import java.util.UUID;

/** Неизменные данные для первичного BeginProofUpload и восстановления после потери ответа. */
public record SealedAttempt(
    UUID attemptId,
    UUID userId,
    UUID challengeId,
    UUID taskId,
    Instant taskDeadlineAt,
    UUID pendingSubmissionId,
    UUID beginOperationId,
    long version
) {
}
