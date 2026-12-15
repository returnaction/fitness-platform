package io.github.returnaction.fitness.videoproof.capture.scheduler;

import io.github.returnaction.fitness.videoproof.capture.service.CaptureAttemptTransactions;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Подбирает истёкшие записи без ожидания строк, которые обслуживает другой экземпляр. */
@Component
@RequiredArgsConstructor
public class CaptureAttemptCleanupJob {
    private final CaptureAttemptTransactions captureAttemptTransactions;
    private final CaptureCleanupProperties properties;
    private final Clock clock;

    /** Каждая партия завершается отдельным commit, граница отбора одна на проход. */
    @Scheduled(fixedDelayString = "${video-proof.capture-cleanup-interval}")
    public void expireAttempts() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int limit = properties.captureCleanupBatchSize();
        while (captureAttemptTransactions.expireBatch(now, limit) == limit) {
            // До первого неполного набора доступных строк.
        }
    }
}
