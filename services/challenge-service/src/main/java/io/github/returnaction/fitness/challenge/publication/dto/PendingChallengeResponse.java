package io.github.returnaction.fitness.challenge.publication.dto;

import java.util.UUID;

/**
 * Ответ на публикацию, которая ещё выполняется. По указанной ссылке автор может узнать её результат.
 */
public record PendingChallengeResponse(UUID operationId, String status, String statusUrl) implements PublicationResult {

    /**
     * Собирает ответ со статусом ожидания и адресом проверки по ID заявки.
     */
    public static PendingChallengeResponse from(UUID operationId) {
        return new PendingChallengeResponse(
            operationId,
            "PENDING",
            "/api/v1/challenge-operations/" + operationId
        );
    }
}
