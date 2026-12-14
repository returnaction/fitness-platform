package io.github.returnaction.fitness.identity.registration.model;

import java.util.UUID;

/** Данные для выдачи сессии после завершения регистрации. */
public record RegistrationCredentials(UUID userId,
                                      String userStatus,
                                      String operationStatus,
                                      String passwordHash) {

    @Override
    public String toString() {
        return "RegistrationCredentials[redacted]";
    }
}
