package io.github.returnaction.fitness.videoproof.processing.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingPartRow;
import io.github.returnaction.fitness.videoproof.processing.repository.projection.ProcessingSubmissionRow;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает неизменяемые входные данные 029 только для подтверждённой передачи этой задачи. */
public interface ProcessingSourceRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Загружает манифест один раз независимо от количества фрагментов. */
    @Query(value = """
        select s.id as "submissionId", a.id as "attemptId", a.device_id as "deviceId",
               a.max_duration_seconds as "maxDurationSeconds", a.signed_manifest as "signedManifest"
          from video_processing_jobs j
          join video_submissions s on s.id = j.submission_id
          join video_capture_attempts a on a.id = s.capture_attempt_id and a.pending_submission_id = s.id
         where j.id = :jobId and s.state = 'UPLOADED' and a.state = 'COMPLETED'
        """, nativeQuery = true)
    Optional<ProcessingSubmissionRow> submission(UUID jobId);

    /** Полное соединение не скрывает пропущенные и лишние подтверждения. */
    @Query(value = """
        select coalesce(c.part_number, p.part_number) as "partNumber", c.size_bytes as "sizeBytes",
               c.duration_ms as "durationMs", c.commitment_hash as "commitmentHash",
               p.object_key as "objectKey", p.object_version as "objectVersion", encode(p.sha256, 'hex') as sha256,
               coalesce(p.bucket = :bucket and p.size_bytes = c.size_bytes and p.sha256 = c.sha256, false) as confirmed
          from (select * from capture_commitments where attempt_id = :attemptId) c
          full join (select * from video_parts where submission_id = :submissionId) p using (part_number)
         order by "partNumber"
        """, nativeQuery = true)
    List<ProcessingPartRow> parts(UUID attemptId, UUID submissionId, String bucket);
}
