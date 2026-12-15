package io.github.returnaction.fitness.videoproof.processing.scheduler;

import io.github.returnaction.fitness.videoproof.processing.messaging.ProcessingPublisher;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Публикация и проверка владельцев идут независимо и после завершения транзакций подбора. */
@Component
@RequiredArgsConstructor
public class ProcessingScheduler {
    private static final int DISPATCH_BATCH = 10;
    private final ProcessingJobTransactions processingJobTransactions;
    private final ProcessingPublisher processingPublisher;
    private final Optional<ProcessingWorker> worker;

    @Scheduled(fixedDelayString = "${video-proof.processing.dispatch-delay}")
    public void dispatch() {
        for (int i = 0; i < DISPATCH_BATCH; i++) {
            Optional<UUID> jobId = processingJobTransactions.reserveDispatch();
            if (jobId.isEmpty() || !processingPublisher.publish(jobId.get())) {
                return;
            }
        }
    }

    @Scheduled(fixedDelayString = "${video-proof.processing.recovery-delay}")
    public void recover() {
        List<ProcessingClaim> expired = processingJobTransactions.expired();
        worker.ifPresent(handler -> expired.forEach(handler::recover));
    }
}
