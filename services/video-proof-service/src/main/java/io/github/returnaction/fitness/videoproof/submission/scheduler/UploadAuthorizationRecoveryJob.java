package io.github.returnaction.fitness.videoproof.submission.scheduler;

import io.github.returnaction.fitness.videoproof.submission.service.ProofUploadAuthorizationService;
import io.github.returnaction.fitness.videoproof.submission.service.SealedAttempt;
import io.github.returnaction.fitness.videoproof.submission.service.VideoSubmissionTransactions;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/** За один проход восстанавливает одну партию, освобождая строки до обращения к Challenge. */
@Component
@Slf4j
public class UploadAuthorizationRecoveryJob {
    private final VideoSubmissionTransactions videoSubmissionTransactions;
    private final ProofUploadAuthorizationService proofUploadAuthorizationService;
    private final long rpcTimeoutSeconds;

    public UploadAuthorizationRecoveryJob(VideoSubmissionTransactions videoSubmissionTransactions,
                                          ProofUploadAuthorizationService proofUploadAuthorizationService,
                                          @Value("${video-proof.challenge-grpc.deadline-seconds}") long rpcTimeoutSeconds) {
        this.videoSubmissionTransactions = videoSubmissionTransactions;
        this.proofUploadAuthorizationService = proofUploadAuthorizationService;
        this.rpcTimeoutSeconds = rpcTimeoutSeconds;
    }

    /** Ошибка записи одной попытки не должна лишать остальных возможности получить разрешение вовремя. */
    @Scheduled(fixedDelayString = "${video-proof.challenge.authorization-recovery.fixed-delay}")
    public void recover() {
        for (SealedAttempt attempt : videoSubmissionTransactions.claim(rpcTimeoutSeconds)) {
            try {
                proofUploadAuthorizationService.authorize(attempt, null);
            } catch (DataAccessException | TransactionException failure) {
                log.warn("Не удалось восстановить разрешение operation_id={} error={}",
                    attempt.beginOperationId(), failure.getClass().getSimpleName());
            }
        }
    }
}
