package io.github.returnaction.fitness.identity.session.service;

import static io.github.returnaction.fitness.identity.session.exception.AuthenticationFailureException.Reason.INVALID_REFRESH;
import static io.github.returnaction.fitness.identity.session.exception.AuthenticationFailureException.Reason.REFRESH_ACCOUNT_UNAVAILABLE;

import io.github.returnaction.fitness.identity.registration.repository.UserRoleRepository;
import io.github.returnaction.fitness.identity.security.jwt.AccessTokenSigner;
import io.github.returnaction.fitness.identity.session.model.RefreshToken;
import io.github.returnaction.fitness.identity.session.model.RefreshTokenResult;
import io.github.returnaction.fitness.identity.session.repository.RefreshTokenRepository;
import java.security.MessageDigest;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Ротация refresh и подпись access token в одной транзакции. */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    private final RefreshTokenRepository repository;
    private final AccessTokenSigner signer;
    private final UserRoleRepository roles;

    /** При повторном использовании токена сохраняет отзыв сессии до возврата ошибки клиенту. */
    @Transactional
    public RefreshTokenResult refresh(String input) {
        RefreshToken parsed = RefreshToken.parse(input);
        if (parsed == null) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }

        var location = repository.findSessionAndUserIds(parsed.id());
        if (location == null) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }
        String userStatus = repository.lockUser(location.userId());
        if (userStatus == null) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }
        var session = repository.lockSession(location.sessionId(), location.userId());
        if (session == null) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }
        var token = repository.lockToken(parsed.id(), location.sessionId());
        if (token == null || !MessageDigest.isEqual(token.hash(), parsed.hash())) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }

        if (token.usedAt() != null) {
            repository.revokeSession(location.sessionId());
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }
        if (session.revokedAt() != null || token.revokedAt() != null
                || !session.expiresAt().isAfter(session.checkedAt())
                || !token.expiresAt().isAfter(session.checkedAt())) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }
        if (!"ACTIVE".equals(userStatus)) {
            return RefreshTokenResult.failed(REFRESH_ACCOUNT_UNAVAILABLE);
        }

        RefreshToken replacement = RefreshToken.generate();
        String access;
        try {
            access = signer.sign(location.userId(), location.sessionId(), session.expiresAt(),
                    roles.findRoleCodesByUserId(location.userId()));
        } catch (IllegalArgumentException expired) {
            return RefreshTokenResult.failed(INVALID_REFRESH);
        }
        repository.insertToken(replacement.id(), location.sessionId(), replacement.hash(), session.expiresAt());
        repository.markUsed(parsed.id(), replacement.id());
        long remaining = Duration.between(session.checkedAt(), session.expiresAt()).getSeconds();
        return new RefreshTokenResult(null, access, replacement.encoded(), remaining);
    }
}
