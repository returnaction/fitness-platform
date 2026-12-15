package io.github.returnaction.fitness.videoproof.upload.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Снимок подбора. Время следующей сверки меняется независимо от версии подтверждений. */
public interface VerificationClaim {
    UUID getSubmissionId();
    UUID getAttemptId();
    long getVersion();
    Instant getUploadStartedAt();
    Instant getUploadDeadlineAt();
    Instant getNextVerificationAt();
    Instant getUpdatedAt();
}
