package io.github.returnaction.fitness.challenge.publication.controller;

import java.util.UUID;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

final class PublicationId {
    private PublicationId() {}

    static UUID parse(String value) {
        try {
            var id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Некорректный и сокращённый UUID получают общий ответ invalid_request.
        }
        throw new MethodArgumentTypeMismatchException(value, UUID.class, "id", null, null);
    }
}
