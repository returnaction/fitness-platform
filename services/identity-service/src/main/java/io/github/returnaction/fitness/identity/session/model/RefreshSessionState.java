package io.github.returnaction.fitness.identity.session.model;

import java.time.Instant;

/** Состояние сессии на момент блокировки при обновлении токена. */
public record RefreshSessionState(Instant expiresAt,
                                  Instant revokedAt,
                                  Instant checkedAt) {
}
