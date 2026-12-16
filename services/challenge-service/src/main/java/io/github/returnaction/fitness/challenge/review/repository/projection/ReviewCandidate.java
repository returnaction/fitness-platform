package io.github.returnaction.fitness.challenge.review.repository.projection;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import java.time.Instant;
import java.util.UUID;

/** Условия допуска одной готовой записи с учётом заданий предыдущих дней. */
public interface ReviewCandidate {
    UUID getId();
    UUID getTaskId();
    UUID getSubmissionId();
    UUID getAssetId();
    UUID getAdmissionId();
    Long getAdmissionVersion();
    String getAdmissionState();
    ChallengeParticipantStatus getParticipantStatus();
    String getChallengeStatus();
    String getTaskStatus();
    boolean getEarlierAppeal();
    Instant getFirstAppealDecisionAt();
    Instant getFirstUnstartedDeadline();
    String getExerciseSnapshot();
    String getTargetSnapshot();
}
