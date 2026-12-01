package io.github.returnaction.fitness.challenge.publication.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/**
 * Заявка на публикацию в базе Challenge. Хранит исходную программу, текущий шаг и сведения о ставке, по
 * которым сервис может продолжить работу после сбоя.
 */
@Entity
@Table(name = "challenge_creation_operations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChallengeCreationOperationEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "creator_user_id", nullable = false, updatable = false)
    private UUID creatorUserId;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private UUID idempotencyKey;

    @Column(name = "request_fingerprint", nullable = false, updatable = false)
    private byte[] requestFingerprint;

    @Column(name = "challenge_id", nullable = false, unique = true, updatable = false)
    private UUID challengeId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "publication_payload", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String publicationPayload;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private ChallengeCreationOperationState state;

    @Column(name = "hold_id", unique = true)
    private UUID holdId;

    @Column(name = "release_operation_id", unique = true)
    private UUID releaseOperationId;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "review_reason", length = 64)
    private String reviewReason;

    @Column(name = "failure_code")
    private String failureCode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * Создаёт операцию, готовую к первой попытке резервирования ставки.
     */
    public ChallengeCreationOperationEntity(UUID id,
                                            UUID creatorUserId,
                                            UUID idempotencyKey,
                                            byte[] requestFingerprint,
                                            UUID challengeId,
                                            String publicationPayload,
                                            Instant now) {
        this.id = id;
        this.creatorUserId = creatorUserId;
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint.clone();
        this.challengeId = challengeId;
        this.publicationPayload = publicationPayload;
        this.state = ChallengeCreationOperationState.PENDING_RESERVE;
        this.nextAttemptAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * Проверяет, применим ли пришедший ответ: заявка всё ещё на ожидаемом шаге и не передана на ручную
     * сверку.
     */
    public boolean awaitsResult(ChallengeCreationOperationState expected) {
        return state == expected && reviewReason == null;
    }

    /**
     * Проверяет, наступило ли время назначенной попытки. Заявки на ручной сверке пропускаются.
     */
    public boolean availableAt(Instant now) {
        return nextAttemptAt != null && !nextAttemptAt.isAfter(now) && reviewReason == null;
    }

    /**
     * Учитывает очередную попытку и откладывает следующую на 5, 15, 30, затем на 60 секунд. Так
     * планировщик не повторяет команду сразу же.
     */
    public void beginAttempt(Instant now) {
        int delay = switch (attemptCount) {
            case 0 -> 5;
            case 1 -> 15;
            case 2 -> 30;
            default -> 60;
        };
        attemptCount++;
        updatedAt = now;
        nextAttemptAt = now.plusSeconds(delay);
    }

    /**
     * Переводит заявку на другой шаг, обнуляет счётчик попыток этого шага и задаёт время его выполнения.
     */
    private void transition(ChallengeCreationOperationState next, Instant retryAt, Instant now) {
        state = next;
        updatedAt = now;
        attemptCount = 0;
        nextAttemptAt = retryAt;
    }

    /**
     * Запоминает ID резерва от Coins и разрешает сразу перейти к созданию челленджа.
     */
    public void reserved(UUID hold, Instant now) {
        holdId = hold;
        transition(ChallengeCreationOperationState.RESERVED, now, now);
    }

    /**
     * Сохраняет причину ручной сверки и снимает заявку с расписания автоматических повторов.
     */
    public void requireReview(String reason, Instant now) {
        reviewReason = reason;
        updatedAt = now;
        nextAttemptAt = null;
    }

    /**
     * Когда время старта уже наступило, создаёт ID команды возврата и сохраняет причину отказа.
     * Последующие попытки возврата используют этот ID.
     */
    public void beginRelease(Instant now) {
        releaseOperationId = UUID.randomUUID();
        failureCode = "scheduled_start_passed";
        transition(ChallengeCreationOperationState.RELEASING, now, now);
    }

    /**
     * Отмечает, что челлендж опубликован, и убирает заявку из очереди повторов.
     */
    public void succeeded(Instant now) {
        transition(ChallengeCreationOperationState.SUCCEEDED, null, now);
    }

    /**
     * Сохраняет окончательную причину отказа, чтобы следующий запрос автора получил тот же результат.
     */
    public void failed(String reason, Instant now) {
        failureCode = reason;
        transition(ChallengeCreationOperationState.FAILED, null, now);
    }

    /**
     * Возвращает копию отпечатка исходного запроса для сравнения с повторной заявкой.
     */
    public byte[] getRequestFingerprint() {
        return requestFingerprint.clone();
    }
}
