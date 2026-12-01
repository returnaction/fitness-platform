package io.github.returnaction.fitness.challenge.publication.worker;

import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.publication.service.PublicationProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
@RequiredArgsConstructor
public class PublicationRecoveryWorker {
    private final ChallengeCreationOperationRepository operations;
    private final PublicationProcessor processor;

    @Scheduled(cron = "${challenge.recovery.cron}")
    public void recover() {
        for (var id : operations.dueOperations()) {
            try {
                processor.advance(id);
            } catch (RuntimeException ex) {
                log.warn("Publication recovery failed: operation={}, type={}", id, ex.getClass().getSimpleName());
            }
        }
    }
}
