package io.github.returnaction.fitness.challenge.program.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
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
public class ChallengeParticipantEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "challenge_id", nullable = false)
    private ChallengeEntity challenge;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ChallengeParticipantStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "refund_status", length = 16)
    private RefundStatus refundStatus;

    @Column(name = "refund_operation_id")
    private UUID refundOperationId;

    @Column(name = "refund_next_attempt_at")
    private Instant refundNextAttemptAt;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    @Column(name = "join_sequence", nullable = false)
    private Long joinSequence;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "eliminated_day_id")
    private ChallengeDayEntity eliminatedDay;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Создаёт участие с выделенным для игрока порядковым номером. */
    ChallengeParticipantEntity(ChallengeEntity challenge, UUID player, long sequence, Instant now) {
        this.id = UUID.randomUUID();
        this.challenge = challenge;
        this.userId = player;
        this.status = ChallengeParticipantStatus.JOINED;
        this.joinedAt = now;
        this.joinSequence = sequence;
        this.createdAt = now;
        this.updatedAt = now;
    }
}
