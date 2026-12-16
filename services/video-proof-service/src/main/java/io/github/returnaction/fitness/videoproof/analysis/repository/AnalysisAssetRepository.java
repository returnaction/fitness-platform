package io.github.returnaction.fitness.videoproof.analysis.repository;

import io.github.returnaction.fitness.videoproof.analysis.repository.projection.AnalysisAssetRow;
import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Читает принятую версию видео вместе с заданием до обращения к Challenge. */
public interface AnalysisAssetRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Выбирает только обычные отжимания по снимку разрешения, независимо от текущего каталога. */
    @Transactional(readOnly = true)
    @Query(value = """
        select s.task_id as "taskId", a.object_key as "objectKey", a.object_version as "objectVersion",
               a.size_bytes as "sizeBytes", encode(a.sha256, 'hex') as sha256, a.duration_ms as "durationMs"
          from video_assets a join video_submissions s on s.id = a.submission_id
         where a.submission_id = :submissionId and a.id = :assetId
           and s.task_snapshot @> cast('{"exerciseId":2,"variationId":2}' as jsonb)
        """, nativeQuery = true)
    Optional<AnalysisAssetRow> findPushUps(UUID submissionId, UUID assetId);
}
