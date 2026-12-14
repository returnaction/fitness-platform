package io.github.returnaction.fitness.identity.registration.model;

import java.time.Instant;
import java.util.UUID;

/** Состояние операции регистрации для просмотра и ручного возобновления. */
public record RegistrationRecoveryState(UUID operationId,
                                        String status,
                                        long version,
                                        Instant recoveryBlockedAt,
                                        String lastErrorCode) {
}
