package io.github.returnaction.fitness.challenge.discovery.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import java.time.Instant;
import java.util.UUID;

/** Одно опубликованное задание и сведения об открытом дне его турнира. */
public interface MyTaskRow {

    UUID getChallengeId();
    String getChallengeTitle();
    short getDayNumber();
    Instant getOpensAt();
    Instant getDeadlineAt();
    ChallengeTaskEntity getTask();
}
