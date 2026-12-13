package io.github.returnaction.fitness.videoproof.preparation.repository;

import io.github.returnaction.fitness.videoproof.preparation.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.preparation.repository.projection.TaskPreparationRow;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Читает состояние игрока для подготовки одним запросом. */
public interface TaskPreparationRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /**
     * Передача важнее зафиксированной попытки, затем учитываем активную съёмку.
     * Прерванные до фиксации попытки не препятствуют новой проверке допуска.
     */
    @Transactional(readOnly = true)
    @Query(value = """
        select a.id as "attemptId",
               coalesce(s.state, a.state) as state,
               coalesce(s.failure_code, a.failure_code) as "failureCode",
               coalesce(s.task_deadline_at, a.task_deadline_at) as "taskDeadlineAt",
               s.upload_deadline_at as "uploadDeadlineAt"
          from video_capture_attempts a
          left join video_submissions s on s.capture_attempt_id = a.id
                                       and s.user_id = a.user_id
                                       and s.task_id = a.task_id
         where a.user_id = :userId and a.task_id = :taskId
           and (s.id is not null or a.sealed_at is not null or a.state in ('AUTHORIZED', 'CAPTURING'))
         order by (s.id is not null) desc, (a.sealed_at is not null) desc, a.created_at desc, a.id desc
         limit 1
        """, nativeQuery = true)
    Optional<TaskPreparationRow> findBlockingAttempt(@Param("userId") UUID userId,
                                                     @Param("taskId") UUID taskId);
}
