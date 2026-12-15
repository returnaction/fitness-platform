package io.github.returnaction.fitness.videoproof.submission.repository.projection;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** Текущее состояние попытки и её передачи в одном снимке PostgreSQL. */
public interface SubmissionStatusRow {
    CaptureAttemptState getState();
    UUID getSubmissionId();
    UUID getAuthorizationId();
    String getSubmissionStatus();
    Instant getUploadStartedAt();
    Instant getUploadDeadlineAt();
}
