package io.github.returnaction.fitness.challenge.publication.dto;

import java.util.UUID;

public record PendingChallengeResponse(UUID operationId, String status, String statusUrl) implements PublicationResult {

    public static PendingChallengeResponse from(UUID operationId) {
        return new PendingChallengeResponse(
            operationId,
            "PENDING",
            "/api/v1/challenge-operations/" + operationId
        );
    }
}
