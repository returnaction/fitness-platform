package io.github.returnaction.fitness.videoproof.preparation.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Состояние передачи либо самой попытки, если передача ещё не создана. */
public interface TaskPreparationRow {

    UUID getAttemptId();
    String getState();
    String getFailureCode();
    Instant getTaskDeadlineAt();
    Instant getUploadDeadlineAt();
}
