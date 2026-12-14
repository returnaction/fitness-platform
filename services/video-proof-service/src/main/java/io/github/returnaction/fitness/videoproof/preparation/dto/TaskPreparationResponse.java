package io.github.returnaction.fitness.videoproof.preparation.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

/**
 * Результат подготовки на момент serverTime. Срок дня deadlineAt и срок уже
 * разрешённой передачи uploadDeadlineAt относятся к разным действиям.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TaskPreparationResponse(UUID taskId,
                                      NextAction nextAction,
                                      Instant serverTime,
                                      Instant deadlineAt,
                                      Integer maxDurationSeconds,
                                      UUID attemptId,
                                      Instant uploadDeadlineAt) {
}
