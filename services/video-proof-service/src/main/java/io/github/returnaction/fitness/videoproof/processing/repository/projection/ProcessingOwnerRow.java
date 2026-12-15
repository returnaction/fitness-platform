package io.github.returnaction.fitness.videoproof.processing.repository.projection;

import java.util.UUID;

/** Состояние нужного запуска после получения блокировки. */
public interface ProcessingOwnerRow {
    UUID getSubmissionId();
    String getState();
    boolean isExpired();
}
