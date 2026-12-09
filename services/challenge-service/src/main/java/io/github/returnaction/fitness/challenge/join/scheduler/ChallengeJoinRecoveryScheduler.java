package io.github.returnaction.fitness.challenge.join.scheduler;

import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import java.util.UUID;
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
        for (UUID id : operations.dueOperations()) {
            try {
                joinService.resume(id);
            } catch (RuntimeException failure) {
                log.warn("Join recovery failed: operation={}, type={}", id, failure.getClass().getSimpleName());
            }
        }
    }
}
