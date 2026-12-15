package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** Данные передачи возвращаются только после её фиксации в Video Proof. */
public sealed interface FinishCaptureResponse {
    /** Сервер восстанавливает решение Challenge, выдача ссылок пока недоступна. */
    record Pending(UUID attemptId, CaptureAttemptState state, Instant serverTime) implements FinishCaptureResponse {
    }

    /** Общее число частей и объём включают служебную часть init. */
    record Submission(UUID attemptId, CaptureAttemptState state, UUID submissionId, String submissionStatus,
                      Instant uploadStartedAt, Instant uploadDeadlineAt, int maxPartsPerRequest,
                      int totalParts, long totalBytes, Instant serverTime) implements FinishCaptureResponse {
    }
}
