package io.github.returnaction.fitness.videoproof.processing.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Создаёт задачи при подтверждении и при переходе с версии без сборки видео. */
public interface ProcessingJobCreationRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Первое подтверждение должно создать ровно одну задачу с немедленной отправкой. */
    @Modifying
    @Query(value = """
        insert into video_processing_jobs (id, submission_id, next_dispatch_at, created_at, updated_at)
        values (:id, :submissionId, statement_timestamp(), statement_timestamp(), statement_timestamp())
        """, nativeQuery = true)
    int insert(UUID id, UUID submissionId);

    /** Выбирает только старые подтверждённые передачи без задачи и готового результата. */
    @Query(value = """
        select s.id from video_submissions s
         where s.state = 'UPLOADED'
           and not exists (select 1 from video_processing_jobs j where j.submission_id = s.id)
           and not exists (select 1 from video_assets a where a.submission_id = s.id)
         order by s.id
        """, nativeQuery = true)
    List<UUID> findMissingSubmissions();

    /** Записывает пары идентификаторов одним запросом, сохраняя задачи параллельного запуска. */
    @Modifying
    @Query(value = """
        insert into video_processing_jobs (id, submission_id, next_dispatch_at, created_at, updated_at)
        select id, submission_id, statement_timestamp(), statement_timestamp(), statement_timestamp()
          from unnest(:jobIds, :submissionIds) as missing(id, submission_id)
        on conflict (submission_id) do nothing
        """, nativeQuery = true)
    void insertMissing(UUID[] jobIds, UUID[] submissionIds);
}
