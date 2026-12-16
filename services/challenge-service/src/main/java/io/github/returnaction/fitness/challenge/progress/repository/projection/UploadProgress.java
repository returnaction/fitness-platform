package io.github.returnaction.fitness.challenge.progress.repository.projection;

import java.time.Instant;

/** Состояние задания и сроки, проверяемые после получения блокировки. */
public interface UploadProgress {
    String getStatus();
    boolean getMissedPreviousTask();
    Instant getFirstAppealDecisionAt();
}
