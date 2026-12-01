package io.github.returnaction.fitness.challenge.publication.dto;

/**
 * Два результата, которые сервис может вернуть контроллеру публикации: созданный челлендж или заявку в
 * работе.
 */
public sealed interface PublicationResult permits CreateChallengeResponse, PendingChallengeResponse {
}
