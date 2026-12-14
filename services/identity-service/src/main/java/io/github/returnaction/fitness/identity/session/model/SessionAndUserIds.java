package io.github.returnaction.fitness.identity.session.model;

import java.util.UUID;

/** Идентификаторы сессии и пользователя, которому выдан refresh-токен. */
public record SessionAndUserIds(UUID sessionId,
                                UUID userId) {
}
