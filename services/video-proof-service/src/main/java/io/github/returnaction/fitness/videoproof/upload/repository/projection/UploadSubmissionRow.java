package io.github.returnaction.fitness.videoproof.upload.repository.projection;

import java.time.Instant;

/** Допуск и предельный срок после блокировки передачи. */
public interface UploadSubmissionRow {
    String getState();
    Instant getUploadDeadlineAt();
}
