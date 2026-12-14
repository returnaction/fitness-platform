package io.github.returnaction.fitness.challenge.access.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import java.time.Instant;
import java.util.UUID;

/** Участие игрока и расписание дня конкретного задания. */
public interface TaskAccessRow {

    UUID getChallengeId();
    ChallengeStatus getChallengeStatus();
    ChallengeParticipantStatus getParticipantStatus();
    Instant getOpensAt();
    Instant getDeadlineAt();
}
