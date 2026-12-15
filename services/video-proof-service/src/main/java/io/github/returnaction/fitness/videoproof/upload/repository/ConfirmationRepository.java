package io.github.returnaction.fitness.videoproof.upload.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.ConfirmationRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.LockedUploadRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.PartProgressRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.SubmissionPartRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.UploadPartRow;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.VerificationClaim;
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

    /** Читает в одном снимке только передачу владельца, включая init и ещё не подтверждённые части. */
    @Query(value = """
        select d.id as "deviceId", d.public_key as "publicKey",
               s.state as "submissionState", s.upload_deadline_at as "uploadDeadlineAt",
               s.failure_code as "failureCode", c.part_number as "partNumber", c.size_bytes as "sizeBytes",
               p.part_number is not null as confirmed
          from video_submissions s
          join video_capture_attempts a on a.id = s.capture_attempt_id and a.user_id = s.user_id
                                      and a.pending_submission_id = s.id
          join trusted_capture_devices d on d.id = a.device_id and d.user_id = a.user_id
          join capture_commitments c on c.attempt_id = a.id
          left join video_parts p on p.submission_id = s.id and p.part_number = c.part_number
         where s.id = :submissionId and s.user_id = :userId
         order by c.part_number
        """, nativeQuery = true)
    List<SubmissionPartRow> readProgress(UUID userId, UUID submissionId);

    /** На границе срока переводит в VERIFYING только свободные передачи без известного итога. */
    @Modifying
    @Query(value = """
        with due as (
            select id from video_submissions
             where state = 'UPLOADING' and upload_deadline_at <= :now
             order by upload_deadline_at, id
             limit :batchSize for update skip locked
        )
        update video_submissions s
           set state = 'VERIFYING', updated_at = :now, version = version + 1
          from due where s.id = due.id
        """, nativeQuery = true)
    int expire(Instant now, int batchSize);

    /** Резервирует старейшие готовые передачи на один интервал, не меняя бизнес-версию. */
    @Query(value = """
        with due as (
            select id from video_submissions
             where state = 'VERIFYING' and (next_verification_at is null or next_verification_at <= :now)
             order by coalesce(next_verification_at, updated_at), id
             limit :batchSize for update skip locked
        )
        update video_submissions s set next_verification_at = :retryAt
          from due where s.id = due.id
        returning s.id as "submissionId", s.capture_attempt_id as "attemptId", s.version,
                  s.upload_started_at as "uploadStartedAt", s.upload_deadline_at as "uploadDeadlineAt",
                  s.next_verification_at as "nextVerificationAt", s.updated_at as "updatedAt"
        """, nativeQuery = true)
    List<VerificationClaim> claim(Instant now, Instant retryAt, int batchSize);

    /** Пропускает уже принятые номера и передачи, которые успели измениться после подбора. */
    @Query(value = """
        select c.part_number as "partNumber", c.size_bytes as "sizeBytes", c.sha256, false as confirmed
          from video_submissions s
          join capture_commitments c on c.attempt_id = s.capture_attempt_id
          left join video_parts p on p.submission_id = s.id and p.part_number = c.part_number
         where s.id = :submissionId and s.state = 'VERIFYING' and s.version = :version and p.part_number is null
         order by c.part_number
        """, nativeQuery = true)
    List<UploadPartRow> pending(UUID submissionId, long version);

    /** Откладывает повтор без прогресса, только если его не перехватил другой экземпляр. */
    @Modifying
    @Query(value = """
        update video_submissions set next_verification_at = :retryAt
         where id = :submissionId and state = 'VERIFYING' and version = :version
           and next_verification_at = :claimedUntil
        """, nativeQuery = true)
    int postpone(UUID submissionId, long version, Instant claimedUntil, Instant retryAt);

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
