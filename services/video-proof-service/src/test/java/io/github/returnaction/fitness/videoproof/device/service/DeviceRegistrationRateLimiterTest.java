package io.github.returnaction.fitness.videoproof.device.service;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** Проверяет границы локальной квоты без ожидания реальной минуты. */
class DeviceRegistrationRateLimiterTest {
    private static final Instant START = Instant.parse("2026-12-14T11:24:37.123456Z");
    private final UUID player = UUID.randomUUID();
    private final Clock clock = mock(Clock.class);

    @Test
    void tenthRequestFitsAndOtherPlayerHasIndependentWindow() {
        DeviceRegistrationRateLimiter limiter = limiter(10);
        when(clock.instant()).thenReturn(START);
        for (int i = 0; i < 10; i++) {
            limiter.acquire(player);
        }
        assertThat(retryAfter(limiter, player)).isEqualTo(60);

        UUID other = UUID.randomUUID();
        when(clock.instant()).thenReturn(START.plusSeconds(10));
        limiter.acquire(other);
        when(clock.instant()).thenReturn(START.plusSeconds(60));
        limiter.removeExpiredWindows();
        limiter.acquire(player);
        for (int i = 1; i < 10; i++) {
            limiter.acquire(other);
        }
        assertThat(retryAfter(limiter, other)).isEqualTo(10);
    }

    @Test
    void roundsUpWithoutExtendingWindowOnSuccessOrRejection() {
        DeviceRegistrationRateLimiter limiter = limiter(2);
        when(clock.instant()).thenReturn(START);
        limiter.acquire(player);
        when(clock.instant()).thenReturn(START.plusSeconds(17));
        limiter.acquire(player);
        Instant end = START.plusSeconds(60);
        when(clock.instant()).thenReturn(end.minusSeconds(2).minusNanos(1));
        assertThat(retryAfter(limiter, player)).isEqualTo(3);
        when(clock.instant()).thenReturn(end.minusSeconds(2));
        assertThat(retryAfter(limiter, player)).isEqualTo(2);
        when(clock.instant()).thenReturn(end.minusNanos(1));
        assertThat(retryAfter(limiter, player)).isEqualTo(1);
        when(clock.instant()).thenReturn(end);
        limiter.acquire(player);
        limiter.acquire(player);
        assertThat(retryAfter(limiter, player)).isEqualTo(60);
    }

    @Test
    void onlyOneConcurrentRequestTakesLastSlot() throws Exception {
        DeviceRegistrationRateLimiter limiter = limiter(2);
        when(clock.instant()).thenReturn(START);
        limiter.acquire(player);
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Boolean> attempt = () -> {
            start.await(5, SECONDS);
            try {
                limiter.acquire(player);
                return true;
            } catch (RegistrationRateLimitExceededException denied) {
                assertThat(denied.getRetryAfterSeconds()).isEqualTo(60);
                return false;
            }
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = pool.submit(attempt);
            Future<Boolean> second = pool.submit(attempt);
            assertThat(first.get(5, SECONDS)).isNotEqualTo(second.get(5, SECONDS));
        }
        assertThat(retryAfter(limiter, player)).isEqualTo(60);
    }

    private DeviceRegistrationRateLimiter limiter(int limit) {
        DeviceRegistrationProperties properties = new DeviceRegistrationProperties(
            Duration.ofMinutes(5), 10, limit, Duration.ofHours(24), Duration.ofHours(1), 100);
        return new DeviceRegistrationRateLimiter(properties, clock);
    }

    private static long retryAfter(DeviceRegistrationRateLimiter limiter, UUID userId) {
        return assertThrows(RegistrationRateLimitExceededException.class, () -> limiter.acquire(userId))
            .getRetryAfterSeconds();
    }
}
