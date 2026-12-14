package io.github.returnaction.fitness.identity.registration.model;

import java.util.UUID;

/** Аренда операции регистрации на время обработки одного этапа. */
public record RegistrationLease(UUID operationId,
                                UUID userId,
                                UUID owner,
                                long version) {
}
