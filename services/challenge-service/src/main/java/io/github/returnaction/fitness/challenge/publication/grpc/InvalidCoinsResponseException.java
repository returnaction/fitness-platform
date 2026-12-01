package io.github.returnaction.fitness.challenge.publication.grpc;

/**
 * Означает, что ответ Coins противоречит отправленной команде или формату результата. Публикации
 * потребуется ручная сверка.
 */
public class InvalidCoinsResponseException extends RuntimeException {
}
