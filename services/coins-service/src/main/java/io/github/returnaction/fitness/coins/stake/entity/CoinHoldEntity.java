package io.github.returnaction.fitness.coins.stake.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "coin_holds")
@Getter
@NoArgsConstructor(access =  AccessLevel.PROTECTED)
public class CoinHoldEntity {

    @Id
    @Column(nullable = false, unique = true)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "challenge_id", nullable = false)
    private UUID challengeId;

    @Column(name = "join_operation_id", nullable = false, unique = true)
    private UUID joinOperationId;

    @Column(name = "amount", nullable = false)
    private long amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private CoinHoldStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public CoinHoldEntity(UUID id, UUID userId, UUID challengeId, UUID joinOperationId, long amount, Instant now) {
        this.id = id;
        this.userId = userId;
        this.challengeId = challengeId;
        this.joinOperationId = joinOperationId;
        this.amount = amount;
        this.status = CoinHoldStatus.ACTIVE;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * Помечает активный резерв как возвращённый.
     * Возвращает true, если статус изменился.
     */
    public boolean markReleased(Instant now) {
        if (status != CoinHoldStatus.ACTIVE) {
            return false;
        }

        status = CoinHoldStatus.RELEASED;
        updatedAt = now;
        return true;
    }
}
