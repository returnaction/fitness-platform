package io.github.returnaction.fitness.identity.session.model;

import java.time.Instant;

/** Сохранённый хеш и сроки действия refresh-токена. */
public record RefreshTokenState(byte[] hash,
                                Instant usedAt,
                                Instant revokedAt,
                                Instant expiresAt) {

    public RefreshTokenState {
        hash = hash == null ? null : hash.clone();
    }

    @Override
    public byte[] hash() {
        return hash == null ? null : hash.clone();
    }

    @Override
    public String toString() {
        return "RefreshTokenState[redacted]";
    }
}
