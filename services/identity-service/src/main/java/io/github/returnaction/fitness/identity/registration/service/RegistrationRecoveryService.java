package io.github.returnaction.fitness.identity.registration.service;

import io.github.returnaction.fitness.identity.registration.exception.RecoveryConflictException;
import io.github.returnaction.fitness.identity.registration.model.RegistrationRecoveryState;
import io.github.returnaction.fitness.identity.registration.repository.RegistrationRecoveryRepository;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Внутренний слой: вызывающий обязан заранее проверить
 * identity.registration.recover.
 */
@Service
@RequiredArgsConstructor
public class RegistrationRecoveryService {

    private final RegistrationRecoveryRepository repository;

    @Transactional(readOnly = true)
    public RegistrationRecoveryState read(UUID operationId) {
        return repository.find(operationId, false);
    }

    @Transactional
    public RegistrationRecoveryState resume(UUID operationId, UUID actorUserId, long expectedVersion, String reason) {
        Objects.requireNonNull(actorUserId, "actorUserId");
        if (expectedVersion < 1 || reason == null || reason.isBlank()
                || reason.codePointCount(0, reason.length()) > 500) {
            throw new IllegalArgumentException("Invalid recovery request");
        }
        RegistrationRecoveryState state = repository.find(operationId, true);
        if (state.version() != expectedVersion)
            throw new RecoveryConflictException("version_conflict");
        if (!"PENDING".equals(state.status()) || state.recoveryBlockedAt() == null) {
            throw new RecoveryConflictException("operation_not_blocked");
        }
        int updated = repository.resume(operationId);
        if (updated != 1)
            throw new RecoveryConflictException("operation_busy");
        repository.writeAudit(operationId, actorUserId, reason, state.lastErrorCode());
        return repository.find(operationId, false);
    }
}
