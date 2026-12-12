package io.github.returnaction.fitness.challenge.discovery.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;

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
                              boolean isCreator,
                              @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean insufficientParticipantsAtStart,
                              @JsonInclude(JsonInclude.Include.NON_NULL) RefundStatus myRefundStatus) {
}
