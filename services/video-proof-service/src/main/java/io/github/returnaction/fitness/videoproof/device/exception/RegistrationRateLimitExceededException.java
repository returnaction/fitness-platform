package io.github.returnaction.fitness.videoproof.device.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** До освобождения квоты игрока нужно подождать указанное число секунд. */
@Getter
@RequiredArgsConstructor
public class RegistrationRateLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;
}
