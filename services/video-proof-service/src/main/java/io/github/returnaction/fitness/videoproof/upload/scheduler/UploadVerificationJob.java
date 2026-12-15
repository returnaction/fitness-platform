package io.github.returnaction.fitness.videoproof.upload.scheduler;

import io.github.returnaction.fitness.videoproof.upload.repository.projection.VerificationClaim;
import io.github.returnaction.fitness.videoproof.upload.service.PartConfirmationService;
import io.github.returnaction.fitness.videoproof.upload.service.PartConfirmationTransactions;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Проверяет передачи по очереди после фиксации подбора и освобождения строк PostgreSQL. */
@Component
@RequiredArgsConstructor
@Slf4j
public class UploadVerificationJob {
    private final PartConfirmationTransactions partConfirmationTransactions;
    private final PartConfirmationService partConfirmationService;

    /** При сбое одной передачи остальные продолжают сверку. Повтор обеспечен временем подбора в БД. */
    @Scheduled(fixedDelayString = "${video-proof.upload.recovery.verification-delay}")
    public void verify() {
        for (VerificationClaim claim : partConfirmationTransactions.claim()) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            try {
                partConfirmationService.reconcile(claim);
            } catch (RuntimeException failure) {
                log.warn("Ошибка сверки передачи submission_id={} error={}",
                    claim.getSubmissionId(), failure.getClass().getSimpleName());
            }
        }
    }
}
