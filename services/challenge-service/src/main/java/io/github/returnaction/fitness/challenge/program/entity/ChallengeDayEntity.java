package io.github.returnaction.fitness.challenge.program.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Один день опубликованной программы. По его ID задания привязаны к нужному дню.
 */
@Entity
@Table(name = "challenge_days")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeDayEntity {

    @OneToMany(mappedBy = "day", cascade = CascadeType.PERSIST)
    @OrderBy("position ASC")
    @Getter(AccessLevel.NONE)
    private List<ChallengeTaskEntity> tasks = new ArrayList<>();

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "challenge_id", nullable = false)
    private ChallengeEntity challenge;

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
     * Создаёт день программы. Даты открытия и окончания назначаются позже.
     */
    ChallengeDayEntity(ChallengeEntity challenge, short dayNumber, Instant now) {
        this.id = UUID.randomUUID();
        this.challenge = challenge;
        this.dayNumber = dayNumber;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Возвращает опубликованные задания в порядке позиции. */
    public List<ChallengeTaskEntity> getTasks() {
        return List.copyOf(tasks);
    }

    /** Отсчитывает полные 24 часа на каждый день от общего начала турнира. */
    void scheduleFromStart(Instant startedAt) {
        opensAt = startedAt.plus(dayNumber - 1L, ChronoUnit.DAYS);
        deadlineAt = opensAt.plus(1, ChronoUnit.DAYS);
        updatedAt = startedAt;
    }

    /** Добавляет задание в этот день программы. */
    public void addTask(ChallengeTaskEntity task) {
        task.assignTo(this);
        tasks.add(task);
    }
}
