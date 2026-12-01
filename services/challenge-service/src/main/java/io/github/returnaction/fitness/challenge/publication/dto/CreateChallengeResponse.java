package io.github.returnaction.fitness.challenge.publication.dto;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStatus;

import java.util.UUID;

public record CreateChallengeResponse(UUID challengeId,
                                      ChallengeStatus status,
                                      ChallengeParticipantStatus participationStatus) implements PublicationResult {

    public static CreateChallengeResponse from(UUID challengeId) {
        return new CreateChallengeResponse(challengeId, ChallengeStatus.OPEN, ChallengeParticipantStatus.JOINED);
    }
}
