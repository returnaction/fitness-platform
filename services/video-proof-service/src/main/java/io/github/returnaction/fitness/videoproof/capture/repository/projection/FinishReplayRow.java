package io.github.returnaction.fitness.videoproof.capture.repository.projection;

import java.util.UUID;

/** Манифест и сохранённые серверные ID нужны только при повторе завершения. */
public interface FinishReplayRow extends AttemptRow {
    UUID getPendingSubmissionId();
    UUID getBeginOperationId();
    byte[] getSignedManifest();
}
