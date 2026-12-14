package io.github.returnaction.fitness.videoproof.device.security;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/** Генерирует случайное значение для последующей аттестации ключа Android. */
@Component
public class RegistrationChallengeGenerator {
    private final SecureRandom random = new SecureRandom();

    /** Возвращает новые 32 байта в исходном виде для сохранения в PostgreSQL. */
    public byte[] generate() {
        byte[] challenge = new byte[32];
        random.nextBytes(challenge);
        return challenge;
    }
}
