package io.github.returnaction.fitness.identity.session.model;

import java.time.Instant;

/** Результат проверки сессии и время проверки в базе данных. */
public record SessionVerificationResult(boolean active,
                                        Instant checkedAt) {
}
