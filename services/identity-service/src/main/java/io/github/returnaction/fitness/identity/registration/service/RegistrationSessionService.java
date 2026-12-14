package io.github.returnaction.fitness.identity.registration.service;

import io.github.returnaction.fitness.identity.registration.exception.RegistrationConflictException;
import io.github.returnaction.fitness.identity.registration.exception.RegistrationNotReadyException;
import io.github.returnaction.fitness.identity.registration.repository.RegistrationSessionRepository;
import io.github.returnaction.fitness.identity.session.model.IssuedSession;
import io.github.returnaction.fitness.identity.session.model.RefreshToken;
import io.github.returnaction.fitness.identity.shared.exception.LoginCredentialsChangedException;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Создаёт сессию только для завершённой регистрации с проверенным паролем. */
@Service
@RequiredArgsConstructor
public class RegistrationSessionService {

    private final RegistrationSessionRepository repository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public IssuedSession create(UUID operationId, String password) {
        var row = repository.lockRegistration(operationId);
        if (password == null || !passwordEncoder.matches(password, row.passwordHash())) {
            throw new RegistrationConflictException("idempotency_key_conflict");
        }
        if (!"ACTIVE".equals(row.userStatus()) || !"COMPLETED".equals(row.operationStatus())) {
            throw new RegistrationNotReadyException();
        }
        repository.revokeRegistrationSessions(operationId);
        return issueSession(row.userId(), operationId);
    }

    @Transactional
    public IssuedSession createLogin(UUID userId, String expectedHash, String upgradedHash) {
        boolean available = repository.lockActiveUser(userId);
        if (!available)
            throw new LoginCredentialsChangedException();
        var currentHash = repository.lockPasswordHash(userId);
        if (currentHash == null || !currentHash.equals(expectedHash))
            throw new LoginCredentialsChangedException();
        if (upgradedHash != null) {
            repository.updatePasswordHash(userId, upgradedHash);
        }
        return issueSession(userId, null);
    }

    private IssuedSession issueSession(UUID userId, UUID operationId) {
        UUID sessionId = UUID.randomUUID();
        RefreshToken token = RefreshToken.generate();
        Instant expiresAt = repository.insertSession(sessionId, userId, operationId);
        repository.insertRefresh(token.id(), sessionId, token.hash());
        return new IssuedSession(userId, sessionId, expiresAt, token.encoded());
    }
}
