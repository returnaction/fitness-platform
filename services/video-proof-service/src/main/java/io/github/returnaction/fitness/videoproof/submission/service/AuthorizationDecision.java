package io.github.returnaction.fitness.videoproof.submission.service;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import java.time.Instant;
import java.util.UUID;

/** Отличает проверенное бизнес-решение от ответа, требующего разбора без отказа игроку. */
sealed interface AuthorizationDecision {

    /** Проверенные поля для создания передачи. */
    record Granted(UUID authorizationId, UUID participantId, Instant startedAt, Instant deadlineAt,
                   String snapshot) implements AuthorizationDecision {
    }

    /** Окончательный отказ Challenge для исходной команды. */
    record Denied(String failureCode) implements AuthorizationDecision {
    }

    /** Сохраняет SEALED и останавливает автоматические повторы. */
    record Blocked(String reason) implements AuthorizationDecision {
    }

    /** Проверяет принадлежность результата команде до обработки любого исхода, в том числе отказа. */
    static AuthorizationDecision from(SealedAttempt attempt, BeginProofUploadResponse response) {
        BeginProofUploadOutcome outcome = response.getOutcome();
        if (!attempt.beginOperationId().toString().equals(response.getOperationId())
                || response.hasAuthorization() != (outcome == BeginProofUploadOutcome.AUTHORIZED)) {
            return new Blocked("INVALID_AUTHORIZATION_RESPONSE");
        }
        return switch (outcome) {
            case AUTHORIZED -> validateGrant(attempt, response.getAuthorization());
            case TASK_NOT_FOUND, TASK_UNAVAILABLE, TASK_DEADLINE_PASSED -> new Denied(outcome.name());
            case UPLOAD_ALREADY_STARTED, OPERATION_ID_CONFLICT -> new Blocked(outcome.name());
            default -> new Blocked("INVALID_AUTHORIZATION_RESPONSE");
        };
    }

    /** Срок доставки всегда определяется исходным дедлайном дня, даже при позднем повторе. */
    private static AuthorizationDecision validateGrant(SealedAttempt attempt, ProofUploadAuthorization grant) {
        if (!attempt.pendingSubmissionId().toString().equals(grant.getSubmissionId())
                || !attempt.challengeId().toString().equals(grant.getChallengeId())
                || !attempt.taskId().toString().equals(grant.getTaskId())
                || !grant.hasUploadStartedAt() || !grant.hasTaskDeadlineAt() || !grant.hasUploadDeadlineAt()
                || grant.getTaskSnapshotVersion() != 1 || !complete(grant.getTaskSnapshot())) {
            return new Blocked("INVALID_AUTHORIZATION_RESPONSE");
        }
        try {
            Instant startedAt = instant(grant.getUploadStartedAt());
            Instant deadlineAt = instant(grant.getUploadDeadlineAt());
            if (!attempt.taskDeadlineAt().equals(instant(grant.getTaskDeadlineAt()))
                    || !startedAt.isBefore(attempt.taskDeadlineAt())
                    || !deadlineAt.equals(attempt.taskDeadlineAt().plusSeconds(3600))) {
                return new Blocked("INVALID_AUTHORIZATION_RESPONSE");
            }
            return new Granted(
                uuid(grant.getAuthorizationId()),
                uuid(grant.getParticipantId()),
                startedAt,
                deadlineAt,
                JsonFormat.printer().print(grant.getTaskSnapshot())
            );
        } catch (IllegalArgumentException | InvalidProtocolBufferException malformedGrant) {
            return new Blocked("INVALID_AUTHORIZATION_RESPONSE");
        }
    }

    /** Проверяет наличие всех полей снимка v1, не обращаясь к текущему каталогу. */
    private static boolean complete(ProofTaskSnapshot snapshot) {
        return snapshot.getDayNumber() > 0 && snapshot.getExerciseId() > 0 && snapshot.getVariationId() > 0
            && !snapshot.getExerciseName().isBlank() && !snapshot.getVariationName().isBlank()
            && !snapshot.getDescription().isBlank() && !snapshot.getInstructions().isBlank()
            && !snapshot.getTarget().getMetric().isBlank() && snapshot.getTarget().getValue() > 0
            && !snapshot.getTarget().getUnit().isBlank();
    }

    /** UUID.fromString принимает и сокращённые группы, которых нет в контракте. */
    private static UUID uuid(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException("Некорректный UUID разрешения");
        }
        return id;
    }

    /** До преобразования исключает нормализацию некорректных наносекунд методом Instant.ofEpochSecond. */
    private static Instant instant(Timestamp value) {
        Timestamps.checkValid(value);
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }
}
