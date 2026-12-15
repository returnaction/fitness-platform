package io.github.returnaction.fitness.videoproof.processing.scheduler;

import io.github.returnaction.fitness.videoproof.processing.messaging.ProcessingListener;
import io.github.returnaction.fitness.videoproof.processing.messaging.ProcessingPublisher;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingWorker;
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
    private final ProcessingWorker processingWorker;
    private final ProcessingListener processingListener;

    /** При занятой после сбоя папке не сдвигает сроки отправки следующих задач. */
    @Scheduled(fixedDelayString = "${video-proof.processing.dispatch-delay}")
    public void dispatch() {
        for (int i = 0; i < DISPATCH_BATCH && !processingListener.paused(); i++) {
            Optional<UUID> jobId = processingJobTransactions.reserveDispatch();
            if (jobId.isEmpty() || !processingPublisher.publish(jobId.get())) {
                return;
            }
        }
    }

    /** После таймаута ответ может появиться, когда в БД уже нет истёкших RUNNING. */
    @Scheduled(fixedDelayString = "${video-proof.processing.recovery-delay}")
    public void recover() {
        processingJobTransactions.expired().forEach(processingWorker::recover);
        processingListener.resume();
    }
}
