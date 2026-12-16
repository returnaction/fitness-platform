package io.github.returnaction.fitness.videoproof.playback.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Выбирает принятую версию MP4 только при совпадении файла и отправки с разрешением Moderation. */
public interface PlaybackAssetRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** В 031 у отправки единственный неизменяемый файл первого поколения. */
    @Transactional(readOnly = true)
    @Query(value = """
        select object_key, object_version, size_bytes, encode(sha256, 'hex'), duration_ms
          from video_assets
         where id = :assetId and submission_id = :submissionId
        """, nativeQuery = true)
    Optional<PlaybackAsset> findAccepted(UUID assetId, UUID submissionId);
}
