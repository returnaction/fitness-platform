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
@Table(name = "coin_stake_sets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CoinStakeSetEntity {

    @Id
    @Column(name = "challenge_id", nullable = false, unique = true, updatable = false)
    private UUID challengeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private CoinStakeSetState state;

    @Column(name = "cancellation_id")
    private UUID cancellationId;

    @Column(name = "set_version")
    private Long setVersion;

    @Column(name = "digest")
    private byte[] digest;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public CoinStakeSetEntity(UUID challengeId, Instant now) {
        this.challengeId = challengeId;
        this.state = CoinStakeSetState.OPEN;
        this.createdAt = now;
        this.updatedAt = now;
    }
}
