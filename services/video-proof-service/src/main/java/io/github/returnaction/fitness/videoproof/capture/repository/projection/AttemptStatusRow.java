package io.github.returnaction.fitness.videoproof.capture.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Дополнительные поля чтения без блокировки и обновления активности. */
public interface AttemptStatusRow extends AttemptRow {
    Integer getLastAcceptedPartNumber();
    Boolean getAuthorizationRecoveryBlocked();
    UUID getSubmissionId();
    String getSubmissionStatus();
    Instant getUploadDeadlineAt();
}
