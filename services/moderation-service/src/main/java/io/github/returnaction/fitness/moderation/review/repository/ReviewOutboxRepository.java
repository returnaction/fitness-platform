package io.github.returnaction.fitness.moderation.review.repository;

import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import io.github.returnaction.fitness.moderation.review.repository.projection.ReviewEventRow;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает и подтверждает доставку решений. */
public interface ReviewOutboxRepository extends Repository<ModerationReviewCaseEntity, UUID> {

    /** Курсор не даёт первой пачке с RETRY перекрыть путь следующим событиям. */
    @Query(value = """
        select event_id as "eventId", event_type as "eventType", schema_version as "schemaVersion",
               aggregate_id as "aggregateId", cast(payload as text) as payload, created_at as "createdAt"
          from moderation_outbox
         where published_at is null
           and (created_at, event_id) > (coalesce(cast(:afterTime as timestamptz), '-infinity'), :afterId)
         order by created_at, event_id
         limit :batchSize
        """, nativeQuery = true)
    List<ReviewEventRow> pending(Instant afterTime, UUID afterId, int batchSize);

    /** Сохраняет время первого подтверждения при совпадении проходов нескольких экземпляров. */
    @Modifying
    @Query(value = """
        update moderation_outbox set published_at = statement_timestamp()
         where published_at is null and event_id in (:eventIds)
        """, nativeQuery = true)
    void acknowledge(List<UUID> eventIds);
}
