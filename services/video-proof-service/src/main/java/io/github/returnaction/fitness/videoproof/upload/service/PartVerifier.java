package io.github.returnaction.fitness.videoproof.upload.service;

import java.time.Instant;
import java.util.UUID;

/** Проверяет назначенный объект вне транзакции. Подсказка устройства не доказывает версию. */
public interface PartVerifier {
    /** Сбой хранилища даёт VERIFYING. LATE требует доказательства опоздания или отсутствия после срока. */
    Verification verify(UUID submissionId, int partNumber, String versionHint, long sizeBytes,
                        byte[] sha256, Instant uploadStartedAt, Instant uploadDeadlineAt);

    /** CONFLICT допускает повторную сверку, INTEGRITY_FAILURE означает доказанный окончательный отказ. */
    enum Status {
        CONFIRMED, MISSING, VERIFYING, CONFLICT, LATE, INTEGRITY_FAILURE
    }

    /** Только CONFIRMED несёт проверенную версию и доказанный интервал завершения PUT. */
    record Verification(Status status, String bucket, String objectKey, String objectVersion,
                        Instant completedFrom, Instant completedTo) {
        /** Без подтверждения не сохраняем кандидата в БД. */
        public Verification(Status status) {
            this(status, null, null, null, null, null);
        }
    }
}
