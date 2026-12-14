package io.github.returnaction.fitness.challenge.program.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity.Phase;

import java.util.UUID;

/** Идентификатор и текущий этап операции вступления, которую пора продолжить. */
public interface JoinOperationToResumeProjection {

    UUID getId();
    Phase getStatus();
}
