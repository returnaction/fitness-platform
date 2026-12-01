package io.github.returnaction.fitness.challenge.publication.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * Задание опубликованного дня. Вместе с целью хранит копию сведений об упражнении, актуальных при
 * создании заявки.
 */
@Entity
@Table(name = "challenge_tasks")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeTaskEntity extends NewPublicationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "challenge_day_id", nullable = false)
    private ChallengeDayEntity day;

    @Column(name = "position", nullable = false)
    private Short position;

    @Column(name = "exercise_id", nullable = false)
    private Short exerciseId;

    @Column(name = "variation_id", nullable = false)
    private Short variationId;

    @Column(name = "target_value", nullable = false)
    private Long targetValue;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "target_snapshot", nullable = false)
    private String targetSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "exercise_snapshot", nullable = false)
    private String exerciseSnapshot;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Создаёт задание на указанной позиции и записывает выбранный вариант упражнения, величину цели и оба
     * снимка.
     */
    public ChallengeTaskEntity(Short position,
                               Short exerciseId,
                               Short variationId,
                               Long targetValue,
                               String targetSnapshot,
                               String exerciseSnapshot,
                               Instant now) {
        this.id = UUID.randomUUID();
        this.position = position;
        this.exerciseId = exerciseId;
        this.variationId = variationId;
        this.targetValue = targetValue;
        this.targetSnapshot = targetSnapshot;
        this.exerciseSnapshot = exerciseSnapshot;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Указывает день, в который добавлено задание. */
    void assignTo(ChallengeDayEntity day) {
        this.day = day;
    }
}
