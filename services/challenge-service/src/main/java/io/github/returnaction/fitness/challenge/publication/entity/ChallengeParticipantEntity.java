package io.github.returnaction.fitness.challenge.publication.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/**
 * Запись об участии конкретного пользователя в челлендже. При публикации первым участником становится
 * автор.
 */
@Entity
@Table(name = "challenge_participants")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeParticipantEntity extends NewPublicationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "challenge_id", nullable = false)
    private UUID challengeId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ChallengeParticipantStatus status;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    @Column(name = "join_sequence", nullable = false)
    private Long joinSequence;

    @Column(name = "eliminated_day_id")
    private UUID eliminatedDayId;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 1L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Создаёт запись об участии автора при публикации челленджа. */
    public ChallengeParticipantEntity(UUID id, UUID challengeId, UUID userId, Instant now) {
        this.id = id;
        this.challengeId = challengeId;
        this.userId = userId;
        this.status = ChallengeParticipantStatus.JOINED;
        this.joinedAt = now;
        this.joinSequence = 1L;
        this.createdAt = now;
        this.updatedAt = now;
    }
}
