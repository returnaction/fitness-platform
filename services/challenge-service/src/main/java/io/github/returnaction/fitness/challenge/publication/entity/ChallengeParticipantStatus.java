package io.github.returnaction.fitness.challenge.publication.entity;

/**
 * Положение одного участника в челлендже. При создании челленджа автор получает статус {@code JOINED}.
 */
public enum ChallengeParticipantStatus {
    JOINED,
    ACTIVE,
    AWAITING_DECISION,
    ELIMINATED,
    WINNER,
    COMPLETED
}
