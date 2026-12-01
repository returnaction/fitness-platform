package io.github.returnaction.fitness.challenge.publication.entity;

/**
 * Состояние самого челленджа. Сразу после публикации он открыт для набора участников и имеет статус
 * {@code OPEN}.
 */
public enum ChallengeStatus {
    OPEN,
    ACTIVE,
    AWAITING_RESULTS,
    FINISHED,
    CANCELLED
}
