package io.github.returnaction.fitness.challenge.publication.worker;

import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Slf4j
@RequiredArgsConstructor
public class PublicationRecoveryWorker {

    private final ChallengeCreationOperationRepository operations;
    private final ChallengePublicationService publication;

    @Scheduled(cron = "${challenge.recovery.cron}")
    public void recover() {
        for (UUID id : operations.dueOperations()) {
            try {
                publication.resumePublication(id);
            } catch (RuntimeException ex) {
                log.warn("Publication recovery failed: operation={}, type={}", id, ex.getClass().getSimpleName());
            }
        }
    }
}
