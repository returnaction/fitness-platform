package io.github.returnaction.fitness.videoproof.device.scheduler;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Удаляет истёкшие запросы регистрации после окончания срока хранения. */
@Component
@RequiredArgsConstructor
public class RegistrationChallengeCleanupJob {
    private final DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    private final DeviceRegistrationProperties deviceRegistrationProperties;
    private final Clock clock;

    /** Граница одна на весь запуск. Репозиторий фиксирует каждую партию отдельно. */
    @Scheduled(initialDelayString = "${video-proof.device-registration.cleanup-interval}",
        fixedDelayString = "${video-proof.device-registration.cleanup-interval}")
    public void deleteExpiredChallenges() {
        Instant cutoff = clock.instant().minus(deviceRegistrationProperties.retention()).truncatedTo(ChronoUnit.MICROS);
        int batchSize = deviceRegistrationProperties.cleanupBatchSize();
        int deleted;
        do {
            deleted = deviceRegistrationChallengeRepo.deleteExpiredBatch(cutoff, batchSize);
        } while (deleted == batchSize);
    }
}
