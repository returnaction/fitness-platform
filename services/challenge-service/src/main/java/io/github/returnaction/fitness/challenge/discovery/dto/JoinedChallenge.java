package io.github.returnaction.fitness.challenge.discovery.dto;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;

import java.time.Instant;
import java.util.UUID;

public record JoinedChallenge(UUID challengeId,
                              String title,
                              ChallengeMode mode,
                              ChallengeStatus status,
                              ChallengeParticipantStatus participationStatus,
                              long stakeAmount,
                              long joined,
                              Integer maxParticipants,
                              ChallengeStartMode startMode,
                              Instant scheduledAt,
                              boolean isCreator) {
}
