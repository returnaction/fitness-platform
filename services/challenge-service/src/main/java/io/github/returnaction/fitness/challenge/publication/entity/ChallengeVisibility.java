package io.github.returnaction.fitness.challenge.publication.entity;

/**
 * Видимость челленджа. Для новой публикации валидатор принимает только {@code PUBLIC}.
 */
public enum ChallengeVisibility {
    PUBLIC,
    PRIVATE // TODO в будущем будут приватные challenge. Пока реализации нету.
}
