package io.github.returnaction.fitness.challenge.proof.service;

import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.mapper.ProofAuthorizationMapper;
import io.github.returnaction.fitness.challenge.proof.repository.ChallengeProofAuthorizationRepository;
import io.github.returnaction.fitness.challenge.proof.repository.projection.ProofTaskContext;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.OPERATION_ID_CONFLICT;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_NOT_FOUND;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_UNAVAILABLE;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.UPLOAD_ALREADY_STARTED;

/** Выдаёт единственное разрешение на передачу по заданию и восстанавливает его при потере ответа. */
@Service
public class ProofAuthorizationService {

    private static final Set<String> UNIQUE_KEYS = Set.of(
        "challenge_proof_authorizations_unique_operation",
        "challenge_proof_authorizations_unique_submission",
        "challenge_proof_authorizations_unique_participant_task"
    );

    private final ChallengeProofAuthorizationRepository challengeProofAuthorizationRepo;
    private final ProofAuthorizationMapper proofAuthorizationMapper;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    /** Настраивает отдельный шаблон, чтобы после ожидания блокировки читать уже зафиксированное разрешение. */
    public ProofAuthorizationService(ChallengeProofAuthorizationRepository challengeProofAuthorizationRepo,
                                     ProofAuthorizationMapper proofAuthorizationMapper, Clock clock,
                                     PlatformTransactionManager platformTransactionManager) {
        this.challengeProofAuthorizationRepo = challengeProofAuthorizationRepo;
        this.proofAuthorizationMapper = proofAuthorizationMapper;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(platformTransactionManager);
        transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /** При гонке за идентификатор перечитывает результат один раз после отката, включая ошибку при commit. */
    public BeginProofUploadResponse beginProofUpload(UUID operationId, UUID submissionId, UUID taskId, UUID userId) {
        try {
            return transactionTemplate.execute(status -> decide(operationId, submissionId, taskId, userId, false));
        } catch (RuntimeException exception) {
            if (!isAuthorizationConflict(exception)) {
                throw exception;
            }
            return transactionTemplate.execute(status -> decide(operationId, submissionId, taskId, userId, true));
        }
    }

    /** Блокирует участие до конца транзакции. При восстановлении после UNIQUE повторная вставка исключена. */
    private BeginProofUploadResponse decide(UUID operationId, UUID submissionId, UUID taskId, UUID userId,
                                            boolean recovering) {
        Optional<ProofTaskContext> context = challengeProofAuthorizationRepo.lockTask(userId, taskId);
        if (context.isEmpty()) {
            return denied(operationId, TASK_NOT_FOUND);
        }

        ProofTaskContext task = context.get();
        List<ChallengeProofAuthorizationEntity> matches = challengeProofAuthorizationRepo.findMatches(
            operationId, submissionId, task.getParticipantId(), taskId);
        if (!matches.isEmpty()) {
            return resolveMatches(operationId, submissionId, task, matches);
        }
        if (recovering) {
            throw new IllegalStateException("Conflicting proof authorization not found");
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        TaskAccessResult access = ChallengeTaskAccessService.decide(task, now);
        return switch (access.outcome()) {
            case UNAVAILABLE -> denied(operationId, TASK_UNAVAILABLE);
            case DEADLINE_PASSED -> denied(operationId, TASK_DEADLINE_PASSED);
            case ALLOWED -> {
                ChallengeProofAuthorizationEntity authorization = new ChallengeProofAuthorizationEntity(
                    operationId, submissionId, task.getParticipantId(), task.getTaskId(), now, access.deadlineAt());
                yield proofAuthorizationMapper.authorized(task, challengeProofAuthorizationRepo.save(authorization));
            }
        };
    }

    /** Возвращает данные только для точного повтора проверенного участника. */
    private BeginProofUploadResponse resolveMatches(UUID operationId, UUID submissionId, ProofTaskContext task,
                                                    List<ChallengeProofAuthorizationEntity> matches) {
        if (matches.size() > 1) {
            return denied(operationId, OPERATION_ID_CONFLICT);
        }
        ChallengeProofAuthorizationEntity match = matches.getFirst();
        boolean sameOperation = operationId.equals(match.getOperationId());
        boolean sameSubmission = submissionId.equals(match.getSubmissionId());
        if (!sameOperation && !sameSubmission) {
            return denied(operationId, UPLOAD_ALREADY_STARTED);
        }
        if (sameOperation && sameSubmission && task.getParticipantId().equals(match.getParticipantId())
            && task.getTaskId().equals(match.getTaskId())) {
            return proofAuthorizationMapper.authorized(task, match);
        }
        return denied(operationId, OPERATION_ID_CONFLICT);
    }

    /** Возвращает бизнес-отказ без данных разрешения. */
    private BeginProofUploadResponse denied(UUID operationId, BeginProofUploadOutcome outcome) {
        return BeginProofUploadResponse.newBuilder().setOperationId(operationId.toString()).setOutcome(outcome).build();
    }

    /** Отличает конфликт ключей команды от остальных ошибок целостности, включая коллизию первичного ключа. */
    private boolean isAuthorizationConflict(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                return "23505".equals(violation.getSQLState()) && violation.getConstraintName() != null
                    && UNIQUE_KEYS.contains(violation.getConstraintName());
            }
        }
        return false;
    }
}
