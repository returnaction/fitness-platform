package io.github.returnaction.fitness.challenge.publication.dto;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStatus;

import java.util.UUID;

/**
 * Ответ на успешную публикацию с ID созданного челленджа и статусом участия автора.
 */
public record CreateChallengeResponse(UUID challengeId,
                                      ChallengeStatus status,
                                      ChallengeParticipantStatus participationStatus) implements PublicationResult {

    /**
     * Формирует результат для указанного ID: челлендж открыт, автор уже в числе участников.
     */
    public static CreateChallengeResponse from(UUID challengeId) {
        return new CreateChallengeResponse(challengeId, ChallengeStatus.OPEN, ChallengeParticipantStatus.JOINED);
    }
}
