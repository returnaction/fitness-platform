package io.github.returnaction.fitness.challenge.review.repository;

import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.review.repository.projection.ReviewEventRow;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Короткие операции с Outbox. Транзакция чтения завершается до вызова Moderation. */
public interface ReviewOutboxRepository extends Repository<ChallengeProofAuthorizationEntity, UUID> {

    /** Курсор пропускает повторы, верхняя граница не даёт новым видео бесконечно продлевать проход. */
    @Transactional(readOnly = true)
    @Query(value = """
        SELECT event_id AS "eventId", event_type AS "eventType", schema_version AS "schemaVersion",
               aggregate_id AS "aggregateId", CAST(payload AS text) AS payload, created_at AS "createdAt"
          FROM challenge_outbox
         WHERE published_at IS NULL AND created_at <= :through
           AND (created_at, event_id) > (coalesce(CAST(:afterTime AS timestamptz), '-infinity'), :afterId)
         ORDER BY created_at, event_id LIMIT 1
        """, nativeQuery = true)
    Optional<ReviewEventRow> next(Instant afterTime, UUID afterId, Instant through);

    /** Отмечает только подтверждённое событие, сохраняя время первого подтверждения. */
    @Transactional
    @Modifying
    @Query(value = """
        UPDATE challenge_outbox SET published_at = statement_timestamp()
         WHERE event_id = :eventId AND published_at IS NULL
        """, nativeQuery = true)
    void acknowledge(UUID eventId);
}
