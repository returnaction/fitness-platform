package io.github.returnaction.fitness.videoproof.capture.dto;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** Обязательные nullable-поля остаются в ответе, даже если частей или передачи ещё нет. */
public record CaptureAttemptStatusResponse(
    UUID attemptId,
    UUID taskId,
    CaptureAttemptState state,
    Instant taskDeadlineAt,
    Instant serverTime,
    Instant startedAt,
    Instant sealedAt,
    Instant finishedAt,
    Integer lastAcceptedPartNumber,
    @JsonInclude(NON_NULL) String failureCode,
    @JsonInclude(NON_NULL) Boolean authorizationRecoveryBlocked,
    @JsonInclude(NON_NULL) UUID submissionId,
    @JsonInclude(NON_NULL) String submissionStatus,
    @JsonInclude(NON_NULL) Instant uploadDeadlineAt
) {
}
