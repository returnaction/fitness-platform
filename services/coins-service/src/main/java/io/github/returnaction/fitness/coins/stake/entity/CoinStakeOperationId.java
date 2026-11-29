package io.github.returnaction.fitness.coins.stake.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Embeddable
@Getter
@EqualsAndHashCode
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CoinStakeOperationId {

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 32)
    private CoinStakeOperationKind kind;

    @Column(name = "id", nullable = false)
    private UUID id;

    public CoinStakeOperationId(CoinStakeOperationKind kind, UUID id) {
        this.kind = kind;
        this.id = id;
    }
}
