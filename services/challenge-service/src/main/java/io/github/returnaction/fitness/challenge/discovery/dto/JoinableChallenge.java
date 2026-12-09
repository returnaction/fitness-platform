package io.github.returnaction.fitness.challenge.discovery.dto;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;

import java.time.Instant;
import java.util.UUID;

/**
 * Карточка открытого челленджа. joined включает автора и всех зарегистрированных участников.
 */
public record JoinableChallenge(UUID challengeId,
                                String title,
                                ChallengeMode mode,
                                long stakeAmount,
                                long joined,
                                Integer maxParticipants,
                                ChallengeStartMode startMode,
                                Instant scheduledAt) {
}
