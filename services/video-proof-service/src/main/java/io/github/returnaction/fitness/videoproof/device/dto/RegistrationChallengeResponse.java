package io.github.returnaction.fitness.videoproof.device.dto;

import java.time.Instant;
import java.util.UUID;

/** Одноразовое значение в Base64URL без дополнения для генерации пары ключей в Android Keystore. */
public record RegistrationChallengeResponse(UUID registrationChallengeId, String challenge, Instant expiresAt) {

    /** Скрывает содержимое ответа при журналировании. */
    @Override
    public String toString() {
        return "RegistrationChallengeResponse[redacted]";
    }
}
