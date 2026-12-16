package io.github.returnaction.fitness.challenge.proof.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Неизменяемое разрешение на одну передачу по заданию участника. */
@Entity
@Table(name = "challenge_proof_authorizations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeProofAuthorizationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "operation_id", nullable = false, unique = true, updatable = false)
    private UUID operationId;

    @Column(name = "submission_id", nullable = false, unique = true, updatable = false)
    private UUID submissionId;

    @Column(name = "participant_id", nullable = false, updatable = false)
    private UUID participantId;

    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Column(name = "upload_started_at", nullable = false, updatable = false)
    private Instant uploadStartedAt;

    @Column(name = "task_deadline_at", nullable = false, updatable = false)
    private Instant taskDeadlineAt;

    @Column(name = "upload_deadline_at", nullable = false, updatable = false)
    private Instant uploadDeadlineAt;

    @Column(name = "decided_at", insertable = false, updatable = false)
    private Instant decidedAt;

    /** Отсчитывает дополнительный час от срока задания независимо от момента выдачи. */
    public ChallengeProofAuthorizationEntity(UUID operationId, UUID submissionId, UUID participantId,
                                             UUID taskId, Instant uploadStartedAt, Instant taskDeadlineAt) {
        this.operationId = operationId;
        this.submissionId = submissionId;
        this.participantId = participantId;
        this.taskId = taskId;
        this.uploadStartedAt = uploadStartedAt;
        this.taskDeadlineAt = taskDeadlineAt;
        this.uploadDeadlineAt = taskDeadlineAt.plus(1, ChronoUnit.HOURS);
    }
}
