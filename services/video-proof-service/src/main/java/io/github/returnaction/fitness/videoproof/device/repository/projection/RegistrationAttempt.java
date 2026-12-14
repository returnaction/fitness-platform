package io.github.returnaction.fitness.videoproof.device.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Данные для выбора между первичной аттестацией и подтверждением прежней регистрации. */
public interface RegistrationAttempt {
    byte[] getChallenge();

    Instant getExpiresAt();

    UUID getDeviceId();
}
