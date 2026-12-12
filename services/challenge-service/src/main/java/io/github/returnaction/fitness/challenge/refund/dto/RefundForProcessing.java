package io.github.returnaction.fitness.challenge.refund.dto;

import java.util.UUID;

/**
 * Возврат ставки одного игрока, который сервер взял в работу.
 * При повторе ID операции остаётся прежним. Версия позволяет проверить, что результат относится к текущей попытке.
 */
public record RefundForProcessing(UUID participantId,
                                  UUID challengeId,
                                  UUID refundOperationId,
                                  UUID holdId,
                                  long version) {
}
