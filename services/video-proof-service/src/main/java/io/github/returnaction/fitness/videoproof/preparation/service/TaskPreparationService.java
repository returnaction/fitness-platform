package io.github.returnaction.fitness.videoproof.preparation.service;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
import io.github.returnaction.fitness.videoproof.preparation.dto.NextAction;
import io.github.returnaction.fitness.videoproof.preparation.dto.TaskPreparationResponse;
import io.github.returnaction.fitness.videoproof.preparation.exception.TaskPreparationConflictException;
import io.github.returnaction.fitness.videoproof.preparation.repository.TaskPreparationRepository;
import io.github.returnaction.fitness.videoproof.preparation.repository.projection.TaskPreparationRow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Выбирает продолжение начатой попытки или запрашивает допуск к предпросмотру.
 */
@Service
public final class TaskPreparationService {

    private final TaskPreparationRepository taskPreparationRepo;
    private final ChallengeAccessClient challengeAccessClient;
    private final Clock clock;
    private final int maxDurationSeconds;

    /**
     * Проверяет лимит при запуске, чтобы не выдать недопустимую длительность.
     */
    public TaskPreparationService(TaskPreparationRepository taskPreparationRepo,
                                  ChallengeAccessClient challengeAccessClient,
                                  Clock clock,
                                  @Value("${video-proof.max-duration-seconds}") int maxDurationSeconds) {
        if (maxDurationSeconds <= 0) {
            throw new IllegalArgumentException("Длительность записи должна быть положительной");
        }
        this.taskPreparationRepo = taskPreparationRepo;
        this.challengeAccessClient = challengeAccessClient;
        this.clock = clock;
        this.maxDurationSeconds = maxDurationSeconds;
    }

    /**
     * Транзакция чтения заканчивается при возврате из репозитория, до вызова Challenge.
     */
    public TaskPreparationResponse getTaskPreparation(UUID userId, UUID taskId, Long deadlineMillis) {
        Optional<TaskPreparationRow> attempt = taskPreparationRepo.findBlockingAttempt(userId, taskId);
        if (attempt.isPresent()) {
            return localResult(taskId, attempt.get());
        }

        CheckTaskAccessResponse access = challengeAccessClient.checkTaskAccess(userId, taskId, deadlineMillis);
        return switch (access.getDecision()) {
            case ALLOWED -> new TaskPreparationResponse(
                taskId,
                NextAction.PREVIEW,
                instant(access.getServerTime()),
                instant(access.getDeadlineAt()),
                maxDurationSeconds,
                null,
                null
            );
            case UNAVAILABLE -> throw new TaskPreparationConflictException(
                "task_unavailable", "Task is unavailable.");
            case DEADLINE_PASSED -> throw new TaskPreparationConflictException(
                "task_deadline_passed", "Task deadline has passed.");
            case TASK_ACCESS_DECISION_UNSPECIFIED, UNRECOGNIZED -> throw new ChallengeUnavailableException();
        };
    }

    /**
     * Истечение срока передачи само по себе не доказывает, что части не доставлены вовремя.
     */
    private TaskPreparationResponse localResult(UUID taskId, TaskPreparationRow attempt) {
        Instant now = clock.instant();
        NextAction action = switch (attempt.getState()) {
            case "SEALED" -> NextAction.WAIT_FOR_AUTHORIZATION;
            case "UPLOADING" -> now.isBefore(attempt.getUploadDeadlineAt())
                ? NextAction.RESUME_UPLOAD : NextAction.VERIFYING;
            case "VERIFYING" -> NextAction.VERIFYING;
            case "UPLOADED" -> NextAction.UPLOADED;
            case "AUTHORIZED", "CAPTURING" -> throw new TaskPreparationConflictException(
                "capture_already_active", "Capture is already active.");
            case "FAILED" -> throw finalFailure(attempt.getFailureCode());
            default -> throw new DataRetrievalFailureException("Missing submission for capture attempt.");
        };

        boolean resume = action == NextAction.RESUME_UPLOAD;
        return new TaskPreparationResponse(
            taskId,
            action,
            now,
            attempt.getTaskDeadlineAt(),
            null,
            resume || action == NextAction.WAIT_FOR_AUTHORIZATION ? attempt.getAttemptId() : null,
            resume ? attempt.getUploadDeadlineAt() : null
        );
    }

    /**
     * После фиксации отказ Challenge окончателен даже при истечении срока задания.
     */
    private TaskPreparationConflictException finalFailure(String code) {
        return switch (code) {
            case "UPLOAD_DEADLINE_PASSED" -> new TaskPreparationConflictException(
                "upload_deadline_passed", "Upload deadline has passed.");
            case "INTEGRITY_CHECK_FAILED" -> new TaskPreparationConflictException(
                "integrity_check_failed", "Integrity check failed.");
            case "TASK_NOT_FOUND", "TASK_UNAVAILABLE", "TASK_DEADLINE_PASSED" ->
                new TaskPreparationConflictException("proof_upload_denied", "Proof upload denied.");
            default -> throw new DataRetrievalFailureException("Unknown failure after sealing.");
        };
    }

    /**
     * Сохраняет точность времени, полученного от Challenge.
     */
    private Instant instant(Timestamp timestamp) {
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }
}
