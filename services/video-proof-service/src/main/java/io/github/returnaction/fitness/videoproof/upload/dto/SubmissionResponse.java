package io.github.returnaction.fitness.videoproof.upload.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Снимок передачи с init. Неподтверждённый номер может уже находиться в хранилище. */
public record SubmissionResponse(
    UUID submissionId,
    String status,
    Instant serverTime,
    Instant uploadDeadlineAt,
    int maxPartsPerRequest,
    int totalParts,
    int confirmedParts,
    List<Integer> confirmedPartNumbers,
    List<Integer> unconfirmedPartNumbers,
    long totalBytes,
    long confirmedBytes,
    String failureCode
) {
    /** Сохраняет разбиение номеров неизменным после сборки ответа. */
    public SubmissionResponse {
        confirmedPartNumbers = List.copyOf(confirmedPartNumbers);
        unconfirmedPartNumbers = List.copyOf(unconfirmedPartNumbers);
    }
}
