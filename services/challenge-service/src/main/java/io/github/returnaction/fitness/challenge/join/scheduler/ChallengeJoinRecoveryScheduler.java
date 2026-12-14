package io.github.returnaction.fitness.challenge.join.scheduler;

import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.program.repository.projection.JoinOperationToResumeProjection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** По расписанию возобновляет незавершённые попытки вступления в челлендж. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ChallengeJoinRecoveryScheduler {

    private final JoinOperationRepository operations;
    private final ChallengeJoinService joinService;

    /** Передаёт сервису каждую попытку, для которой наступило время продолжения. */
    @Scheduled(cron = "${challenge.resume-pending-operations.cron}")
    public void recover() {
        for (JoinOperationToResumeProjection attempt : operations.findOperationsToResume()) {
            try {
                joinService.resume(attempt.getId(), attempt.getStatus());
            } catch (RuntimeException failure) {
                log.warn("Join recovery failed: operation={}, type={}", attempt.getId(), failure.getClass().getSimpleName());
            }
        }
    }
}
