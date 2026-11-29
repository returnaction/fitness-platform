package io.github.returnaction.fitness.coins.wallet.entity;

import io.github.returnaction.fitness.coins.wallet.exception.WalletInvariantViolationException;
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
 * Кошелёк создаётся атомарным INSERT; значения по умолчанию задаёт PostgreSQL.
 */
@Entity
@Table(name = "coin_wallets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WalletEntity {

    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "available_balance", nullable = false)
    private long availableBalance;

    @Column(name = "locked_balance", nullable = false)
    private long lockedBalance;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Начисляет доступные монеты и обновляет время изменения.
     * Переполнение BIGINT — нарушение инварианта, а не отрицательный баланс.
     */
    public void creditAvailable(long amount, Instant now) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        try {
            availableBalance = Math.addExact(availableBalance, amount);
        } catch (ArithmeticException exception) {
            throw new WalletInvariantViolationException();
        }
        updatedAt = now;
    }

    /**
     * Переносит указанное количество монет из доступного баланса в резерв.
     * При успехе обновляет время изменения кошелька и возвращает {@code true}.
     * Если монет не хватает, возвращает {@code false} и сохраняет прежние балансы и время.
     */
    public boolean tryReserve(long amount, Instant now) {
        if (amount <= 0) throw new IllegalArgumentException("amount must be positive");
        if (availableBalance < amount) return false;

        long newLockedBalance;
        try {
            newLockedBalance = Math.addExact(lockedBalance, amount);
        } catch (ArithmeticException exception) {
            throw new WalletInvariantViolationException();
        }

        availableBalance -= amount;
        lockedBalance = newLockedBalance;
        updatedAt = now;
        return true;
    }

    /**
     * Возвращает указанное количество монет из резерва в доступный баланс.
     */
    public void releaseReserved(long amount, Instant now) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (lockedBalance < amount) {
            throw new WalletInvariantViolationException();
        }

        creditAvailable(amount, now);
        lockedBalance -= amount;
    }
}
