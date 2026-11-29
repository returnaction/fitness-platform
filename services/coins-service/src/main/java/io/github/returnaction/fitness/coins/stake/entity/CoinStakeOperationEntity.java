package io.github.returnaction.fitness.coins.stake.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "coin_stake_operations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CoinStakeOperationEntity {

    @EmbeddedId
    private CoinStakeOperationId operationId;

    @Column(name = "challenge_id", nullable = false, updatable = false)
    private UUID challengeId;

    @Column(name = "request_hash", nullable = false, updatable = false)
    private byte[] requestHash;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result", nullable = false, columnDefinition = "jsonb", updatable = false)
    private String result;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public CoinStakeOperationEntity(CoinStakeOperationId operationId,
                                    UUID challengeId,
                                    byte[] requestHash,
                                    String result,
                                    Instant createdAt) {
        this.operationId = operationId;
        this.challengeId = challengeId;
        this.requestHash = requestHash.clone();
        this.result = result;
        this.createdAt = createdAt;
    }

    public byte[] getRequestHash() {
        return requestHash.clone();
    }
}
