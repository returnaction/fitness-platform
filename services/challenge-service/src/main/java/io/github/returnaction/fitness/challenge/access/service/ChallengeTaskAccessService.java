package io.github.returnaction.fitness.challenge.access.service;

import io.github.returnaction.fitness.challenge.access.dto.TaskAccessDecision;
import io.github.returnaction.fitness.challenge.access.dto.TaskAccessDecision.Outcome;
import io.github.returnaction.fitness.challenge.access.repository.ChallengeTaskAccessRepository;
import io.github.returnaction.fitness.challenge.access.repository.projection.TaskAccessRow;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Проверяет право игрока выполнить задание без резервирования этого права. */
@Service
@RequiredArgsConstructor
public class ChallengeTaskAccessService {

    private final Clock clock;
    private final ChallengeTaskAccessRepository challengeTaskAccessRepo;

    /** Отсутствие задания или участия оставляет запрос без решения. */
    @Transactional(readOnly = true)
    public Optional<TaskAccessDecision> checkTaskAccess(UUID userId, UUID taskId) {
        Instant now = clock.instant();
        return challengeTaskAccessRepo.findTaskAccess(userId, taskId)
            .map(task -> decide(task, now));
    }

    /** Сравнивает время без округления. Истечение срока имеет приоритет над статусами. */
    private TaskAccessDecision decide(TaskAccessRow task, Instant now) {
        Instant opensAt = task.getOpensAt();
        Instant deadlineAt = task.getDeadlineAt();
        if (opensAt == null || deadlineAt == null || now.isBefore(opensAt)) {
            return new TaskAccessDecision(Outcome.UNAVAILABLE, now, null, null);
        }
        if (!now.isBefore(deadlineAt)) {
            return new TaskAccessDecision(Outcome.DEADLINE_PASSED, now, null, null);
        }

        ChallengeParticipantStatus status = task.getParticipantStatus();
        boolean eligible = status == ChallengeParticipantStatus.ACTIVE
            || status == ChallengeParticipantStatus.AWAITING_DECISION;
        if (task.getChallengeStatus() != ChallengeStatus.ACTIVE || !eligible) {
            return new TaskAccessDecision(Outcome.UNAVAILABLE, now, null, null);
        }
        return new TaskAccessDecision(Outcome.ALLOWED, now, deadlineAt, task.getChallengeId());
    }
}
