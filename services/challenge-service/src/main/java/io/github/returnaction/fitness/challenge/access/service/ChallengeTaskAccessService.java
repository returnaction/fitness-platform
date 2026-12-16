package io.github.returnaction.fitness.challenge.access.service;

import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult;
import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult.Outcome;
import io.github.returnaction.fitness.challenge.access.repository.ChallengeTaskAccessRepository;
import io.github.returnaction.fitness.challenge.access.repository.projection.TaskAccessRow;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;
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
    public Optional<TaskAccessResult> checkTaskAccess(UUID userId, UUID taskId) {
        Instant now = clock.instant();
        return challengeTaskAccessRepo.findTaskAccess(userId, taskId)
            .map(task -> decide(task, now, task.getMissedPreviousTask()
                || TaskProgressService.appealExpired(task.getFirstAppealDecisionAt(), now)));
    }

    /** Сравнивает время без округления. Истечение срока имеет приоритет над статусами. */
    public static TaskAccessResult decide(TaskAccessRow task, Instant now, boolean participationBlocked) {
        Instant opensAt = task.getOpensAt();
        Instant deadlineAt = task.getDeadlineAt();
        if (opensAt == null || deadlineAt == null || now.isBefore(opensAt)) {
            return new TaskAccessResult(Outcome.UNAVAILABLE, now, null, null);
        }
        if (!now.isBefore(deadlineAt)) {
            return new TaskAccessResult(Outcome.DEADLINE_PASSED, now, null, null);
        }

        ChallengeParticipantStatus status = task.getParticipantStatus();
        boolean eligible = status == ChallengeParticipantStatus.ACTIVE
            || status == ChallengeParticipantStatus.AWAITING_DECISION;
        if (task.getChallengeStatus() != ChallengeStatus.ACTIVE || !eligible || participationBlocked) {
            return new TaskAccessResult(Outcome.UNAVAILABLE, now, null, null);
        }
        return new TaskAccessResult(Outcome.ALLOWED, now, deadlineAt, task.getChallengeId());
    }
}
