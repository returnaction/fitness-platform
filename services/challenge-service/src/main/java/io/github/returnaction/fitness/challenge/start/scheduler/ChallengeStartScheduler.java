package io.github.returnaction.fitness.challenge.start.scheduler;

import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Одна пода проверяет турниры, которым пора стартовать, и отменяет их при недоборе. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChallengeStartScheduler {
    // Из десяти секунд прохода последние три оставляем на завершение транзакции.
    private static final Duration TIME_TO_BEGIN_CHECKS = Duration.ofSeconds(7);
    private static final Duration LOCK_DURATION = Duration.ofSeconds(30);
    private static final int BATCH_SIZE = 20;

    private final LockProvider locks;
    private final ChallengeRepository challengeRepo;
    private final ChallengeStartService challengeStartService;
    private final Clock clock;
    private UUID lastCheckedId = new UUID(0, 0);

    /** Пока другая пода держит общую блокировку, этот запуск пропускается. */
    @Scheduled(cron = "${challenge.start.cron}")
    public void checkChallenges() {
        Optional<SimpleLock> lock = locks.lock(
            new LockConfiguration(clock.instant(), "challenge-start", LOCK_DURATION, Duration.ZERO));
        if (lock.isEmpty()) {
            return;
        }
        try {
            checkReadyChallenges();
        } finally {
            lock.get().unlock();
        }
    }

    /** Каждый турнир получает свою транзакцию. Если строка занята, переходим к следующему. */
    private void checkReadyChallenges() {
        long started = System.nanoTime();
        List<UUID> candidates = challengeRepo.findChallengesReadyToStartAtSchedule(
            clock.instant(), lastCheckedId, Limit.of(BATCH_SIZE));
        for (UUID id : candidates) {
            if (System.nanoTime() - started >= TIME_TO_BEGIN_CHECKS.toNanos()) {
                break;
            }
            lastCheckedId = id;
            try {
                challengeStartService.startOrCancelChallenge(id);
            } catch (PessimisticLockingFailureException ex) {
                log.debug("Турнир {} занят. Проверим его в следующем проходе.", id);
            }
        }
    }
}
