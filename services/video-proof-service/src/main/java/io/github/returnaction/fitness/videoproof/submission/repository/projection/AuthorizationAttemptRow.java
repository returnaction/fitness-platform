package io.github.returnaction.fitness.videoproof.submission.repository.projection;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import io.github.returnaction.fitness.videoproof.submission.service.SealedAttempt;
import java.time.Instant;
import java.util.UUID;

/** Параметры команды и состояние попытки при подборе партии и после блокировки. */
public interface AuthorizationAttemptRow {
    UUID getAttemptId();
    UUID getUserId();
    UUID getChallengeId();
    UUID getTaskId();
    Instant getTaskDeadlineAt();
    UUID getPendingSubmissionId();
    UUID getBeginOperationId();
    long getVersion();
    CaptureAttemptState getState();
    String getAuthorizationBlockReason();

    /** Перенос срока фонового повтора не меняет ни ID, ни версию исходной команды. */
    default SealedAttempt command() {
        return new SealedAttempt(getAttemptId(), getUserId(), getChallengeId(), getTaskId(),
            getTaskDeadlineAt(), getPendingSubmissionId(), getBeginOperationId(), getVersion());
    }
}
