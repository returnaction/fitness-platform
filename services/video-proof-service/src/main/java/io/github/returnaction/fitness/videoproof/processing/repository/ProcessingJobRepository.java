package io.github.returnaction.fitness.videoproof.processing.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingJobRow;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingOwnerRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Подбор и захват задач сборки. Все сроки определяются часами PostgreSQL. */
public interface ProcessingJobRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** По CHECK только ожидающие задачи имеют next_dispatch_at. Публикация не расходует попытку. */
    @Query(value = """
        with due as (
            select id from video_processing_jobs
             where next_dispatch_at <= statement_timestamp()
             order by next_dispatch_at, id
             limit 1 for update skip locked
        )
        update video_processing_jobs j
           set next_dispatch_at = statement_timestamp() + interval '60 seconds',
               updated_at = statement_timestamp()
          from due where j.id = due.id
        returning j.id
        """, nativeQuery = true)
    Optional<UUID> reserveDispatch();

    @Query(value = "select state from video_processing_jobs where id = :jobId for update", nativeQuery = true)
    Optional<String> lockState(UUID jobId);

    /** После получения блокировки сравниваем срок с началом этого запроса, а не транзакции. */
    @Query(value = """
        update video_processing_jobs
           set state = 'RUNNING', attempt_count = attempt_count + 1,
               lease_until = statement_timestamp() + :timeoutMillis * interval '1 millisecond',
               next_dispatch_at = null, next_attempt_at = null, last_error_code = null,
               updated_at = statement_timestamp()
         where id = :jobId and (next_attempt_at is null or next_attempt_at <= statement_timestamp())
        returning id as "jobId", attempt_count as "attemptCount", lease_until as "leaseUntil"
        """, nativeQuery = true)
    Optional<ProcessingJobRow> start(UUID jobId, long timeoutMillis);

    /** Последняя сверка не создаёт шестой запуск. */
    @Query(value = """
        select id as "jobId", attempt_count as "attemptCount", lease_until as "leaseUntil"
          from video_processing_jobs
         where id = :jobId and next_attempt_at <= statement_timestamp()
        """, nativeQuery = true)
    Optional<ProcessingJobRow> reconciliation(UUID jobId);

    @Query(value = """
        select id as "jobId", attempt_count as "attemptCount", lease_until as "leaseUntil"
          from video_processing_jobs
         where state = 'RUNNING' and lease_until <= statement_timestamp()
         order by lease_until, id
        """, nativeQuery = true)
    List<ProcessingJobRow> expired();

    /** Сначала получаем блокировку нужного запуска, затем проверяем срок по текущим часам БД. */
    @Query(value = """
        with owner as materialized (
            select submission_id, state, lease_until from video_processing_jobs
             where id = :jobId and attempt_count = :attemptCount for update
        )
        select submission_id as "submissionId", state, coalesce(lease_until <= clock_timestamp(), false) as expired
          from owner
        """, nativeQuery = true)
    Optional<ProcessingOwnerRow> lockOwner(UUID jobId, int attemptCount);

    /** После блокировки владелец неизменен до конца транзакции. Нулевая задержка завершает работу. */
    @Modifying
    @Query(value = """
        update video_processing_jobs
           set state = :state, last_error_code = :errorCode, lease_until = null,
               next_attempt_at = statement_timestamp() + nullif(:delayMinutes, 0) * interval '1 minute',
               next_dispatch_at = statement_timestamp() + nullif(:delayMinutes, 0) * interval '1 minute',
               updated_at = statement_timestamp()
         where id = :jobId
        """, nativeQuery = true)
    int finish(UUID jobId, String state, String errorCode, int delayMinutes);

    /** Вставляет единственную принятую версию вместе с завершением задачи. */
    @Modifying
    @Query(value = """
        insert into video_assets (id, submission_id, object_key, object_version, size_bytes, sha256, duration_ms, created_at)
        values (:id, :submissionId, :objectKey, :objectVersion, :sizeBytes, decode(:sha256, 'hex'),
                :durationMs, statement_timestamp())
        """, nativeQuery = true)
    int insertAsset(UUID id, UUID submissionId, String objectKey, String objectVersion, long sizeBytes,
                    String sha256, long durationMs);
}
