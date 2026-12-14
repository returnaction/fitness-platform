package io.github.returnaction.fitness.videoproof.device.exception;

import java.time.Duration;
import lombok.Getter;

/** До освобождения квоты игрока нужно подождать указанное число секунд. */
@Getter
public class RegistrationRateLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    /** Для Retry-After неполную секунду округляем вверх. */
    public RegistrationRateLimitExceededException(Duration wait) {
        retryAfterSeconds = wait.toSeconds() + (wait.getNano() == 0 ? 0 : 1);
    }
}
