package io.github.returnaction.fitness.videoproof.processing.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Номер и срок одного запуска. При последней сверке срока запуска нет. */
public interface ProcessingJobRow {
    UUID getJobId();
    int getAttemptCount();
    Instant getLeaseUntil();
}
