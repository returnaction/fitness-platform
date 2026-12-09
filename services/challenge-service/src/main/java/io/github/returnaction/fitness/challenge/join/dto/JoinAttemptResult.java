package io.github.returnaction.fitness.challenge.join.dto;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity;

/** Попытка вступления и признак того, что её создал текущий запрос. */
public record JoinAttemptResult(ChallengeJoinOperationEntity operation, boolean newlyCreated) {}
