package io.github.returnaction.fitness.identity.session.dto;

import io.github.returnaction.fitness.identity.session.validation.ValidLoginCredentials;

/** Данные входа. Пробелы по краям email удаляются до проверки формата. */
@ValidLoginCredentials
public record LoginRequest(String email, String password) {

    public LoginRequest {
        if (email != null) {
            email = email.strip();
        }
    }

    @Override
    public String toString() {
        return "LoginRequest[email=<redacted>, password=<redacted>]";
    }
}
