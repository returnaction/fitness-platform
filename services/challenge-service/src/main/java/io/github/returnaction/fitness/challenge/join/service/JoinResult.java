package io.github.returnaction.fitness.challenge.join.service;

import java.util.UUID;

/** Исход попытки вступления с точки зрения игрока. */
public sealed interface JoinResult {

    /** Игрок занял место в указанном челлендже. */
    record Joined(UUID challengeId) implements JoinResult {}

    /** По этому ID игрок может узнать окончательный результат попытки. */
    record Pending(UUID operationId) implements JoinResult {}

    /** Окончательный отказ с сохранённой причиной. */
    record Rejected(String code) implements JoinResult {}
}
