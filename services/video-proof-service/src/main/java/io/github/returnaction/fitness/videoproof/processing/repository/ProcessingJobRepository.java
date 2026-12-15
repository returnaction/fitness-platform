package io.github.returnaction.fitness.videoproof.processing.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingJobRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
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
}
