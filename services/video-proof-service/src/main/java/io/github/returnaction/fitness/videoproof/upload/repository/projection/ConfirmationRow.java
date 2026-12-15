package io.github.returnaction.fitness.videoproof.upload.repository.projection;

import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import java.time.Instant;

/** Ключ устройства и границы доказательства доставки до сетевой сверки. */
public interface ConfirmationRow extends AttemptRow {
    String getSubmissionState();
    Instant getUploadStartedAt();
    Instant getUploadDeadlineAt();
}
