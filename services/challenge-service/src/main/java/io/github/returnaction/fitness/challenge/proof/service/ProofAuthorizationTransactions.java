package io.github.returnaction.fitness.challenge.proof.service;

import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import io.github.returnaction.fitness.challenge.progress.repository.projection.UploadProgress;
import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;
import io.github.returnaction.fitness.challenge.proof.dto.ProofAuthorizationResult;
import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.mapper.ProofAuthorizationMapper;
import io.github.returnaction.fitness.challenge.proof.repository.ChallengeProofAuthorizationRepository;
import io.github.returnaction.fitness.challenge.proof.repository.projection.ProofTaskContext;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static io.github.returnaction.fitness.challenge.proof.dto.ProofAuthorizationResult.denied;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.OPERATION_ID_CONFLICT;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_NOT_FOUND;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_UNAVAILABLE;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.UPLOAD_ALREADY_STARTED;

/** Выдача разрешения и чтение после конфликта выполняются в отдельных транзакциях. */
@Service
@RequiredArgsConstructor
public class ProofAuthorizationTransactions {

    private final ChallengeProofAuthorizationRepository challengeProofAuthorizationRepo;
    private final TaskProgressRepository taskProgressRepo;
    private final ProofAuthorizationMapper proofAuthorizationMapper;
    private final Clock clock;

    /** Проверяет повтор до проверки срока, чтобы вернуть уже выданное разрешение даже после дедлайна. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProofAuthorizationResult issue(UUID operationId, UUID submissionId, UUID taskId, UUID userId) {
        Optional<ProofTaskContext> context = challengeProofAuthorizationRepo.lockTask(userId, taskId);
        if (context.isEmpty()) {
            return denied(TASK_NOT_FOUND);
        }

        ProofTaskContext task = context.get();
        return findExisting(operationId, submissionId, task)
            .orElseGet(() -> issueNew(operationId, submissionId, task));
    }

    /** После отката повторяем только чтение. Для блокировки участника нужна обычная транзакция. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ProofAuthorizationResult recover(UUID operationId, UUID submissionId, UUID taskId, UUID userId) {
        Optional<ProofTaskContext> context = challengeProofAuthorizationRepo.lockTask(userId, taskId);
        if (context.isEmpty()) {
            return denied(TASK_NOT_FOUND);
        }
        return findExisting(operationId, submissionId, context.get())
            .orElseThrow(() -> new IllegalStateException("Conflicting proof authorization not found"));
    }

    /** После блокировки участия и задания сверяет время и фиксирует начало передачи вместе с разрешением. */
    private ProofAuthorizationResult issueNew(UUID operationId, UUID submissionId, ProofTaskContext task) {
        UploadProgress progress = taskProgressRepo.lockForUpload(task.getParticipantId(), task.getTaskId());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        boolean blocked = progress != null && (progress.getMissedPreviousTask()
            || TaskProgressService.appealExpired(progress.getFirstAppealDecisionAt(), now));
        TaskAccessResult access = ChallengeTaskAccessService.decide(task, now, blocked);
        return switch (access.outcome()) {
            case UNAVAILABLE -> denied(TASK_UNAVAILABLE);
            case DEADLINE_PASSED -> denied(TASK_DEADLINE_PASSED);
            case ALLOWED -> {
                if (progress == null || !"NOT_STARTED".equals(progress.getStatus())) {
                    yield denied(TASK_UNAVAILABLE);
                }
                taskProgressRepo.startUpload(task.getParticipantId(), task.getTaskId());
                ChallengeProofAuthorizationEntity authorization = new ChallengeProofAuthorizationEntity(
                    operationId, submissionId, task.getParticipantId(), task.getTaskId(), now, access.deadlineAt());
                yield proofAuthorizationMapper.authorized(task, challengeProofAuthorizationRepo.save(authorization));
            }
        };
    }

    /** Возвращает данные только для точного повтора проверенного участника. */
    private Optional<ProofAuthorizationResult> findExisting(UUID operationId, UUID submissionId, ProofTaskContext task) {
        List<ChallengeProofAuthorizationEntity> matches = challengeProofAuthorizationRepo.findMatches(
            operationId, submissionId, task.getParticipantId(), task.getTaskId());
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        if (matches.size() > 1) {
            return Optional.of(denied(OPERATION_ID_CONFLICT));
        }
        ChallengeProofAuthorizationEntity match = matches.getFirst();
        boolean sameOperation = operationId.equals(match.getOperationId());
        boolean sameSubmission = submissionId.equals(match.getSubmissionId());
        if (!sameOperation && !sameSubmission) {
            return Optional.of(denied(UPLOAD_ALREADY_STARTED));
        }
        if (sameOperation && sameSubmission && task.getParticipantId().equals(match.getParticipantId())
            && task.getTaskId().equals(match.getTaskId())) {
            return Optional.of(proofAuthorizationMapper.authorized(task, match));
        }
        return Optional.of(denied(OPERATION_ID_CONFLICT));
    }
}
