package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Ограничивает число проверок ключа одного игрока на этом экземпляре Video Proof. */
@Component
@RequiredArgsConstructor
public class DeviceRegistrationRateLimiter {
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final DeviceRegistrationProperties deviceRegistrationProperties;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, Window> windows = new ConcurrentHashMap<>();

    /** Атомарно учитывает попытку, включая повтор. Новые запросы не сдвигают конец окна. */
    public void acquire(UUID userId) {
        windows.compute(userId, (id, window) -> {
            Instant now = clock.instant();
            if (window == null || !now.isBefore(window.expiresAt())) {
                return new Window(now.plus(WINDOW), 1);
            }
            if (window.requests() >= deviceRegistrationProperties.maxRegistrationsPerMinute()) {
                Duration wait = Duration.between(now, window.expiresAt());
                long retryAfterSeconds = Math.ceilDiv(wait.toNanos(), TimeUnit.SECONDS.toNanos(1));
                throw new RegistrationRateLimitExceededException(retryAfterSeconds);
            }
            return new Window(window.expiresAt(), window.requests() + 1);
        });
    }

    /** Освобождает память ушедших игроков. Сброс квоты не зависит от запуска очистки. */
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void removeExpiredWindows() {
        Instant now = clock.instant();
        windows.values().removeIf(window -> !now.isBefore(window.expiresAt()));
    }

    /** Граница минуты от первой попытки и число принятых за неё запросов. */
    private record Window(Instant expiresAt, int requests) {}
}
