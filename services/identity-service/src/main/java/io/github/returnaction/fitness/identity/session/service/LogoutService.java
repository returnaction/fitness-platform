package io.github.returnaction.fitness.identity.session.service;

import io.github.returnaction.fitness.identity.session.model.RefreshToken;
import io.github.returnaction.fitness.identity.session.repository.RefreshTokenRepository;
import io.github.returnaction.fitness.identity.shared.exception.InvalidAccessTokenException;
import java.security.MessageDigest;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class LogoutService {

    private final RefreshTokenRepository repository;
    private final TransactionTemplate transactions;

    public void logout(String token) {
        RefreshToken parsed = RefreshToken.parse(token);
        if (parsed == null) {
            return;
        }
        var location = repository.findSessionAndUserIds(parsed.id());
        if (location == null)
            return;
        transactions.executeWithoutResult(status -> {
            if (repository.lockUser(location.userId()) == null)
                return;
            if (repository.lockSession(location.sessionId(), location.userId()) == null)
                return;
            var saved = repository.lockToken(parsed.id(), location.sessionId());
            if (saved != null && MessageDigest.isEqual(saved.hash(), parsed.hash()))
                repository.revokeSession(location.sessionId());
        });
    }

    public void logoutAll(UUID userId) {
        transactions.executeWithoutResult(status -> {
            if (repository.lockUser(userId) == null)
                throw new InvalidAccessTokenException();
            repository.revokeAllSessions(userId);
        });
    }
}
