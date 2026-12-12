package io.github.returnaction.fitness.challenge.refund.service;

import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.refund.dto.RefundForProcessing;
import jakarta.annotation.PostConstruct;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Выдаёт обработчику одну порцию возвратов после фиксации захвата в PostgreSQL. */
@Service
public class RefundClaimService {

    private static final int PROCESSING_SECONDS_PER_REFUND = 2;

    private final ChallengeParticipantRepository challengeParticipantRepo;
    private final Clock clock;
    private final int batchSize;
    private final int rpcDeadlineSeconds;

    public RefundClaimService(ChallengeParticipantRepository challengeParticipantRepo,
                              Clock clock,
                              @Value("${challenge.refunds.batch-size}") int batchSize,
                              @Value("${challenge.coins-grpc.deadline-seconds}") int rpcDeadlineSeconds) {
        this.challengeParticipantRepo = challengeParticipantRepo;
        this.clock = clock;
        this.batchSize = batchSize;
        this.rpcDeadlineSeconds = rpcDeadlineSeconds;
    }

    /** Проверяет настройки захвата при старте приложения. */
    @PostConstruct
    void validateSettings() {
        if (batchSize < 1 || rpcDeadlineSeconds < 1) {
            throw new IllegalArgumentException("Refund batch size and Coins RPC deadline must be positive");
        }
    }

    /** Откладывает повтор на время обработки всей порции, сохраняя исходные UUID команд. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<RefundForProcessing> takeRefundsForProcessing() {
        long leaseSeconds = batchSize * ((long) rpcDeadlineSeconds + PROCESSING_SECONDS_PER_REFUND);
        Instant now = clock.instant();
        Instant nextAttemptAt = now.plusSeconds(leaseSeconds);
        return challengeParticipantRepo.takeRefundsForProcessing(batchSize, now, nextAttemptAt);
    }
}
