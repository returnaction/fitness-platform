package io.github.returnaction.fitness.challenge.access.dto;

import java.time.Instant;
import java.util.UUID;

/** Решение на момент serverTime. Срок и турнир указаны только при допуске. */
public record TaskAccessDecision(Outcome outcome, Instant serverTime, Instant deadlineAt, UUID challengeId) {

    /** Исход проверки для участника турнира. */
    public enum Outcome {
        ALLOWED,
        UNAVAILABLE,
        DEADLINE_PASSED
    }
}
