package io.github.returnaction.fitness.challenge.program.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.SourceType;
import java.time.Instant;
import java.util.UUID;

/** Попытка вступления со стабильными идентификаторами денежных команд. */
@Entity
@Table(name = "challenge_join_operations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeJoinOperationEntity {
    /** Зафиксированный шаг обработки попытки. */
    public enum Phase { PENDING_RESERVE, RESERVED, CONFIRMED, RELEASING, FAILED }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "challenge_id", nullable = false, updatable = false)
    private UUID challengeId;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private UUID idempotencyKey;

    @Column(name = "amount", nullable = false, updatable = false)
    private long amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private Phase status;

    @Column(name = "hold_id", unique = true)
    private UUID holdId;

    @Column(name = "release_operation_id", unique = true)
    private UUID releaseOperationId;

    @Column(name = "failure_code")
    private String failureCode;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp(source = SourceType.DB)
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Проверяет, что для ожидаемой фазы назначен вызов и его время уже наступило. */
    public boolean isDue(Phase expectedPhase, Instant now) {
        return status == expectedPhase && nextAttemptAt != null && !nextAttemptAt.isAfter(now);
    }

    /** При вставке обе метки задаёт один now(). Перед первым RPC назначаем повтор. */
    public boolean reserveNeverStarted() {
        return status == Phase.PENDING_RESERVE && createdAt.equals(nextAttemptAt);
    }

    /** Назначает время повтора RPC. Пустое время приостанавливает автоматические повторы. */
    public void scheduleRetry(Instant time) {
        nextAttemptAt = time;
    }

    /** Запоминает подтверждённый Coins резерв для проверки места. */
    public void reserved(UUID hold, Instant now) {
        status = Phase.RESERVED;
        holdId = hold;
        nextAttemptAt = now;
    }

    /** Назначает постоянный ID команды возврата и сохраняет причину. */
    public void release(String reason, Instant now) {
        status = Phase.RELEASING;
        failureCode = reason;
        releaseOperationId = UUID.randomUUID();
        nextAttemptAt = now;
    }

    /** Завершает вступление вместе с записью участника. */
    public void confirm() {
        status = Phase.CONFIRMED;
        nextAttemptAt = null;
    }

    /** Завершает попытку и снимает её с очереди повтора. */
    public void fail(String reason) {
        status = Phase.FAILED;
        failureCode = reason;
        nextAttemptAt = null;
    }
}
