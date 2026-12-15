package io.github.returnaction.fitness.videoproof.processing.repository.projection;

import java.util.UUID;

/** Подписанный состав одной завершённой записи, уже проверенный при SEALED. */
public interface ProcessingSubmissionRow {
    UUID getSubmissionId();
    UUID getAttemptId();
    UUID getDeviceId();
    int getMaxDurationSeconds();
    byte[] getSignedManifest();
}
