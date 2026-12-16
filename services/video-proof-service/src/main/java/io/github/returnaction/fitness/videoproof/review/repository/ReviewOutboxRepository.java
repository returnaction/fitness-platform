package io.github.returnaction.fitness.videoproof.review.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.review.repository.projection.ReviewEventRow;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Записывает факты передачи и готовности, читает только неподтверждённые события. */
public interface ReviewOutboxRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Для новой сборки передаём ID, при старте проверяем все готовые MP4 одним запросом. */
    @Modifying
    @Query(value = """
        insert into video_proof_outbox (event_id, event_type, schema_version, aggregate_id, payload,
                                        created_at, submission_id, generation)
        select gen_random_uuid(), 'video.ready', 1, s.id,
               jsonb_build_object('submissionId', s.id, 'authorizationId', s.authorization_id,
                                  'taskId', s.task_id, 'assetId', a.id, 'assetGeneration', 1),
               a.created_at, s.id, 1
          from video_assets a join video_submissions s on s.id = a.submission_id
         where cast(:submissionId as uuid) is null or a.submission_id = :submissionId
         order by a.submission_id
        on conflict (submission_id, generation) where event_type = 'video.ready' do nothing
        """, nativeQuery = true)
    int insertReady(UUID submissionId);

    /** Вызывается один раз при переходе передачи в FAILED под блокировкой этой передачи. */
    @Modifying
    @Query(value = """
        insert into video_proof_outbox (event_id, event_type, schema_version, aggregate_id, payload, created_at)
        select gen_random_uuid(), 'video.upload_failed', 1, id,
               jsonb_build_object('submissionId', id, 'authorizationId', authorization_id,
                                  'taskId', task_id, 'failureCode', failure_code),
               failed_at
          from video_submissions where id = :submissionId
        """, nativeQuery = true)
    int insertFailure(UUID submissionId);

    /** Курсор не даёт первой пачке с RETRY перекрыть путь следующим событиям. */
    @Query(value = """
        select event_id as "eventId", event_type as "eventType", schema_version as "schemaVersion",
               aggregate_id as "aggregateId", cast(payload as text) as payload, created_at as "createdAt"
          from video_proof_outbox
         where published_at is null
           and (created_at, event_id) > (coalesce(cast(:afterTime as timestamptz), '-infinity'), :afterId)
         order by created_at, event_id
         limit :batchSize
        """, nativeQuery = true)
    List<ReviewEventRow> pending(Instant afterTime, UUID afterId, int batchSize);

    /** Сохраняет время первого подтверждения при совпадении проходов нескольких экземпляров. */
    @Modifying
    @Query(value = """
        update video_proof_outbox set published_at = statement_timestamp()
         where published_at is null and event_id in (:eventIds)
        """, nativeQuery = true)
    void acknowledge(List<UUID> eventIds);
}
