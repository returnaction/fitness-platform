package io.github.returnaction.fitness.challenge.publication.entity;

/**
 * Шаг, на котором находится заявка: ожидание резерва, подтверждённый резерв, возврат, успех или
 * окончательный отказ. По нему планировщик выбирает следующее действие.
 */
public enum ChallengeCreationOperationState {
    PENDING_RESERVE,
    RESERVED,
    RELEASING,
    SUCCEEDED,
    FAILED
}
