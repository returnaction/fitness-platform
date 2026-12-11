package io.github.returnaction.fitness.challenge.program.entity;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Опубликованный челлендж в PostgreSQL: кто его создал, какова ставка, когда он стартует и сколько
 * участников может вступить.
 */
@Entity
@Table(name = "challenges")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeEntity {

    @OneToMany(mappedBy = "challenge", cascade = CascadeType.PERSIST)
    @OrderBy("dayNumber ASC")
    @Getter(AccessLevel.NONE)
    private List<ChallengeDayEntity> days = new ArrayList<>();

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "creator_user_id", nullable = false, updatable = false)
    private UUID creatorUserId;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "description", length = 200)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 32)
    private ChallengeMode mode;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ChallengeStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "cancellation_reason", length = 64)
    private CancellationReason cancellationReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "visibility", nullable = false, length = 32)
    private ChallengeVisibility visibility;

    @Column(name = "stake_amount", nullable = false)
    private Long stakeAmount;

    @Column(name = "min_participants", nullable = false)
    private Integer minParticipants;

    @Column(name = "max_participants")
    private Integer maxParticipants;

    @Column(name = "duration_days", nullable = false)
    private Short durationDays;

    @Enumerated(EnumType.STRING)
    @Column(name = "start_mode", nullable = false, length = 32)
    private ChallengeStartMode startMode;

    @Column(name = "scheduled_start_at")
    private Instant scheduledStartAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "extension_max_count", nullable = false)
    private Integer extensionMaxCount;

    @Column(name = "extension_count", nullable = false)
    private Integer extensionCount;

    @Column(name = "extension_interval_seconds")
    private Long extensionIntervalSeconds;

    @Column(name = "next_join_sequence", nullable = false)
    private Long nextJoinSequence;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Создаёт опубликованный челлендж после подтверждения резерва ставки автора.
     */
    public ChallengeEntity(UUID challengeId,
                           UUID creatorUserId,
                           String title,
                           String description,
                           ChallengeMode mode,
                           long stakeAmount,
                           int minParticipants,
                           Integer maxParticipants,
                           short durationDays,
                           ChallengeStartMode startMode,
                           Instant scheduledStartAt,
                           Instant now) {
        this.id = challengeId;
        this.creatorUserId = creatorUserId;
        this.title = title;
        this.description = description;
        this.mode = mode;
        this.stakeAmount = stakeAmount;
        this.minParticipants = minParticipants;
        this.maxParticipants = maxParticipants;
        this.durationDays = durationDays;
        this.startMode = startMode;
        this.scheduledStartAt = scheduledStartAt;
        this.status = ChallengeStatus.OPEN;
        this.visibility = ChallengeVisibility.PUBLIC;
        this.extensionMaxCount = 0;
        this.extensionCount = 0;
        this.nextJoinSequence = 2L;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Добавляет день в программу и возвращает его для заполнения заданиями. */
    public ChallengeDayEntity addDay(short dayNumber, Instant now) {
        ChallengeDayEntity day = new ChallengeDayEntity(this, dayNumber, now);
        days.add(day);
        return day;
    }

    /** Фиксирует фактическое начало и назначает сроки сохранённым дням программы. */
    public void start(Instant now) {
        if (status != ChallengeStatus.OPEN || days.size() != durationDays) {
            throw new IllegalStateException("Expected an open challenge with a complete program");
        }
        for (int i = 0; i < days.size(); i++) {
            ChallengeDayEntity day = days.get(i);
            if (day.getDayNumber() != i + 1) {
                throw new IllegalStateException("Expected consecutive program days starting at 1");
            }
            day.scheduleFromStart(now);
        }
        status = ChallengeStatus.ACTIVE;
        startedAt = now;
        updatedAt = now;
    }

    /** Отменяет набор, если к назначенному сроку не набралось достаточно участников. */
    public void cancelForInsufficientParticipants(Instant now) {
        status = ChallengeStatus.CANCELLED;
        cancellationReason = CancellationReason.INSUFFICIENT_PARTICIPANTS;
        updatedAt = now;
    }

    /** Создаёт участие автора с первым номером вступления в опубликованный челлендж. */
    public ChallengeParticipantEntity createAuthorParticipation(Instant now) {
        return new ChallengeParticipantEntity(this, creatorUserId, 1L, now);
    }

    /** Выдаёт очередной номер участнику под блокировкой челленджа. */
    public ChallengeParticipantEntity join(UUID player, Instant now) {
        updatedAt = now;
        return new ChallengeParticipantEntity(this, player, nextJoinSequence++, now);
    }
}
