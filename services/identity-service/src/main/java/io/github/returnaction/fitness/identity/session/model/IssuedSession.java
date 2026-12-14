package io.github.returnaction.fitness.identity.session.model;

import java.time.Instant;
import java.util.UUID;

/** Новая сессия для подписи access-токена в той же транзакции. */
public record IssuedSession(UUID userId, UUID sessionId, Instant expiresAt, String refreshToken) {

    @Override
    public String toString() {
        return "IssuedSession[redacted]";
    }
}
