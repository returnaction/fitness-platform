package io.github.returnaction.fitness.videoproof.upload.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.ConfirmationRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.LockedUploadRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.PartProgressRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает разрешение и сохраняет доказательства одной партии в PostgreSQL. */
public interface ConfirmationRepository extends Repository<VideoCaptureAttemptEntity, UUID> {

    /** Исходная регистрация владельца и разрешение для проверки до обращения к S3. */
    @Query(value = """
        select a.id as "attemptId", d.id as "deviceId", d.status as "deviceStatus",
               d.attestation_mode as "attestationMode", d.public_key as "publicKey",
               s.state as "submissionState", s.upload_started_at as "uploadStartedAt",
               s.upload_deadline_at as "uploadDeadlineAt"
          from video_submissions s
          join video_capture_attempts a on a.id = s.capture_attempt_id and a.user_id = s.user_id
                                      and a.pending_submission_id = s.id
          join trusted_capture_devices d on d.id = a.device_id and d.user_id = a.user_id
         where s.id = :submissionId and s.user_id = :userId
        """, nativeQuery = true)
    Optional<ConfirmationRow> findSubmission(UUID userId, UUID submissionId);

    /** Сериализует клиентскую и фоновую запись по одной передаче. */
    @Query(value = """
        select state, version, upload_deadline_at as "uploadDeadlineAt"
          from video_submissions
         where id = :submissionId and capture_attempt_id = :attemptId
           for update
        """, nativeQuery = true)
    LockedUploadRow lockForConfirmation(UUID submissionId, UUID attemptId);

    /** Отдельный снимок после блокировки видит commit конкурента, даже если он завершился во время ожидания. */
    @Query(value = """
        select c.part_number as "partNumber", c.size_bytes as "sizeBytes", p.part_number is not null as confirmed
          from capture_commitments c
          left join video_parts p on p.submission_id = :submissionId and p.part_number = c.part_number
         where c.attempt_id = :attemptId
        """, nativeQuery = true)
    List<PartProgressRow> progress(UUID submissionId, UUID attemptId);

    /** Размер и хеш получены из неизменяемых описаний этой попытки и проверены по версии S3. */
    @Modifying
    @Query(value = """
        insert into video_parts(submission_id, part_number, bucket, object_key, object_version, size_bytes, sha256,
                                storage_completed_from, storage_completed_to, confirmed_at)
        select :submissionId, part_number, :bucket, :objectKey, :objectVersion, size_bytes, sha256,
               :completedFrom, :completedTo, :now
          from capture_commitments where attempt_id = :attemptId and part_number = :number
        """, nativeQuery = true)
    int insert(UUID submissionId, UUID attemptId, int number, String bucket, String objectKey, String objectVersion,
               Instant completedFrom, Instant completedTo, Instant now);

    /** Даже частичный прогресс меняет бизнес-версию, но не расписание уже назначенной сверки. */
    @Modifying
    @Query(value = """
        update video_submissions
           set state = :state, version = version + 1, updated_at = :now, failure_code = :failureCode,
               uploaded_at = case when :state = 'UPLOADED' then cast(:now as timestamptz) end,
               failed_at = case when :state = 'FAILED' then cast(:now as timestamptz) end,
               next_verification_at = case when :state = 'VERIFYING' then next_verification_at end
         where id = :submissionId and version = :version
        """, nativeQuery = true)
    int updateSubmission(UUID submissionId, long version, String state, String failureCode, Instant now);

    /** Итог записи меняется в той же транзакции, что последняя часть или доказанный отказ. */
    @Modifying
    @Query(value = """
        update video_capture_attempts
           set state = :state, version = version + 1, updated_at = :now, finished_at = :now, failure_code = :failureCode
         where id = :attemptId and state = 'UPLOAD_STARTED'
        """, nativeQuery = true)
    int finishAttempt(UUID attemptId, String state, String failureCode, Instant now);
}
