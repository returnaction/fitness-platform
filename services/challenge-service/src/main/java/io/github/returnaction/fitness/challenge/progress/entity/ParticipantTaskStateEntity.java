package io.github.returnaction.fitness.challenge.progress.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/** Даёт JPQL выдачи и камеры доступ к текущему состоянию задания, которое обновляется через SQL. */
@Entity
@Immutable
@Table(name = "participant_task_states")
@IdClass(ParticipantTaskStateEntity.Key.class)
public class ParticipantTaskStateEntity {

    /** Одна строка на пару участия и задания. */
    public record Key(UUID participantId, UUID taskId) {
    }

    @Id
    @Column(name = "participant_id", nullable = false, updatable = false)
    private UUID participantId;

    @Id
    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Column(name = "status", nullable = false, length = 24, updatable = false)
    private String status;
}
