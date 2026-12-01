package io.github.returnaction.fitness.challenge.publication.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * Один день опубликованной программы. По его ID задания привязаны к нужному дню.
 */
@Entity
@Table(name = "challenge_days")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeDayEntity extends NewPublicationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "challenge_id", nullable = false)
    private UUID challengeId;

    @Column(name = "day_number", nullable = false)
    private Short dayNumber;

    @Column(name = "opens_at")
    private Instant opensAt;

    @Column(name = "deadline_at")
    private Instant deadlineAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Связывает номер дня с челленджем и сохраняет переданные сроки открытия и окончания дня.
     */
    public ChallengeDayEntity(UUID id,
                              UUID challengeId,
                              Short dayNumber,
                              Instant opensAt,
                              Instant deadlineAt,
                              Instant now) {
        this.id = id;
        this.challengeId = challengeId;
        this.dayNumber = dayNumber;
        this.opensAt = opensAt;
        this.deadlineAt = deadlineAt;
        this.createdAt = now;
        this.updatedAt = now;
    }
}
