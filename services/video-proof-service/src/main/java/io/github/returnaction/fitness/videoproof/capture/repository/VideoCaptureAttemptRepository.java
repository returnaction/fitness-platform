package io.github.returnaction.fitness.videoproof.capture.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.AttemptStatusRow;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.FinishReplayRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Команды создания и смены состояния попытки в PostgreSQL. */
public interface VideoCaptureAttemptRepository extends Repository<VideoCaptureAttemptEntity, UUID> {
    String ATTEMPT = """
        select a.id as "attemptId", a.task_id as "taskId", a.device_id as "deviceId",
               a.challenge_id as "challengeId", a.version,
               a.start_operation_id as "operationId", a.state, a.task_deadline_at as "taskDeadlineAt",
               a.created_at as "createdAt", a.started_at as "startedAt", a.last_activity_at as "lastActivityAt",
               a.finished_at as "finishedAt", a.sealed_at as "sealedAt", a.failure_code as "failureCode",
               cast(a.capture_settings || jsonb_build_object('maxDurationSeconds', a.max_duration_seconds,
                   'fragmentDurationSeconds', a.fragment_duration_seconds) as text) as settings,
               d.status as "deviceStatus", d.attestation_mode as "attestationMode", d.public_key as "publicKey"
        """;
    String OWNED = """
          from video_capture_attempts a
          join trusted_capture_devices d on d.id = a.device_id and d.user_id = a.user_id
        """;
    String BY_ID = " where a.id = :attemptId and a.user_id = :userId";

    @Transactional(readOnly = true)
    @Query(value = ATTEMPT + OWNED + " where a.user_id = :userId and a.start_operation_id = :operationId",
        nativeQuery = true)
    Optional<AttemptRow> replay(UUID userId, UUID operationId);

    /** Следующий запрос получает свежий снимок после ожидания, даже если на момент входа не было попыток. */
    @Query(value = """
        select 1 from pg_advisory_xact_lock(hashtextextended(concat(cast(:userId as text), cast(:taskId as text)), 0))
        """, nativeQuery = true)
    int lockTask(UUID userId, UUID taskId);

    /** Блокируем регистрацию даже при отсутствии попытки. Повтор имеет приоритет над запретом новой записи. */
    @Query(value = ATTEMPT + """
          from trusted_capture_devices d
          left join video_capture_attempts a on a.user_id = d.user_id and
               (a.start_operation_id = :operationId or
                (a.task_id = :taskId and (a.sealed_at is not null or a.state in ('AUTHORIZED', 'CAPTURING'))))
         where d.id = :deviceId and d.user_id = :userId
         order by (a.start_operation_id = :operationId) desc, (a.sealed_at is not null) desc
         limit 1 for update of d
        """, nativeQuery = true)
    Optional<AttemptRow> lockForCreation(UUID userId, UUID taskId, UUID deviceId, UUID operationId);

    @Modifying
    @Query(value = """
        insert into video_capture_attempts
            (id, user_id, challenge_id, task_id, device_id, start_operation_id, state, max_duration_seconds,
             fragment_duration_seconds, capture_settings, task_deadline_at, last_activity_at, version, created_at, updated_at)
        values (:id, :userId, :challengeId, :taskId, :deviceId, :operationId, 'AUTHORIZED', :duration,
                :fragment, cast(:settings as jsonb) - 'maxDurationSeconds' - 'fragmentDurationSeconds',
                :deadline, :now, 1, :now, :now)
        """, nativeQuery = true)
    void authorize(UUID id, UUID userId, UUID challengeId, UUID taskId, UUID deviceId, UUID operationId,
                   int duration, int fragment, String settings, Instant deadline, Instant now);

    @Transactional(readOnly = true)
    @Query(value = ATTEMPT + OWNED + BY_ID, nativeQuery = true)
    Optional<AttemptRow> findOwned(UUID userId, UUID attemptId);

    @Query(value = ATTEMPT + OWNED + BY_ID + " for update of a, d", nativeQuery = true)
    Optional<AttemptRow> lockOwned(UUID userId, UUID attemptId);

    /** Видимый конфликт имеет приоритет над сроком. Гонку с ещё не завершённой фиксацией разрешит UNIQUE. */
    @Query(value = ATTEMPT + """
        , exists (select 1 from video_capture_attempts other
                   where other.user_id = :userId and other.finish_operation_id = :key
                     and other.id <> :attemptId) as "keyConflict"
        """ + OWNED + BY_ID + " for update of a, d", nativeQuery = true)
    Optional<FinishLock> lockForFinish(UUID userId, UUID attemptId, UUID key);

    interface FinishLock extends AttemptRow {
        boolean isKeyConflict();
    }

    /** Ключ завершения уникален для игрока, в том числе при гонке разных попыток. */
    @Transactional(readOnly = true)
    @Query(value = ATTEMPT + """
        , a.signed_manifest as "signedManifest", a.pending_submission_id as "pendingSubmissionId",
          a.begin_operation_id as "beginOperationId"
        """ + OWNED + " where a.user_id = :userId and a.finish_operation_id = :key", nativeQuery = true)
    Optional<FinishReplayRow> findFinish(UUID userId, UUID key);

    /** Привязывает ключ повтора и команду Challenge к неизменяемому составу записи. */
    @Modifying
    @Query(value = """
        update video_capture_attempts
           set state = 'SEALED', sealed_at = :now, signed_manifest = :signedManifest,
               finish_operation_id = :key, pending_submission_id = :submissionId, begin_operation_id = :beginId,
               next_authorization_retry_at = :retryAt, updated_at = :now, version = version + 1
         where id = :attemptId and state = 'CAPTURING'
        """, nativeQuery = true)
    int seal(UUID attemptId, UUID key, byte[] signedManifest, UUID submissionId, UUID beginId,
             Instant retryAt, Instant now);

    @Transactional(readOnly = true)
    @Query(value = ATTEMPT + """
        , a.authorization_block_reason is not null as "authorizationRecoveryBlocked",
          s.id as "submissionId", s.state as "submissionStatus", s.upload_deadline_at as "uploadDeadlineAt",
          (select max(c.part_number) from capture_commitments c where c.attempt_id = a.id) as "lastAcceptedPartNumber"
        """ + OWNED + " left join video_submissions s on s.capture_attempt_id = a.id" + BY_ID, nativeQuery = true)
    Optional<AttemptStatusRow> status(UUID userId, UUID attemptId);

    @Modifying
    @Query(value = """
        update video_capture_attempts set state = 'CAPTURING', started_at = :now,
               last_activity_at = :now, updated_at = :now, version = version + 1
         where id = :attemptId and state = 'AUTHORIZED'
        """, nativeQuery = true)
    int start(UUID attemptId, Instant now);

    @Modifying
    @Query(value = """
        update video_capture_attempts set state = :state, failure_code = :failureCode,
               finished_at = :now, updated_at = :now, version = version + 1
         where id = :attemptId and state in ('AUTHORIZED', 'CAPTURING')
        """, nativeQuery = true)
    int finishInterrupted(UUID attemptId, String state, String failureCode, Instant now);

    /** Для отбора и повторной проверки действуют одни сроки, включая запас после выдачи FINAL. */
    String EXPIRED = """
          a.state in ('AUTHORIZED', 'CAPTURING') and (
            a.task_deadline_at <= :now
            or (a.state = 'AUTHORIZED' and a.created_at
                + cast(a.capture_settings ->> 'cameraStartTimeoutSeconds' as integer) * interval '1 second' <= :now)
            or (a.state = 'CAPTURING' and (
              a.last_activity_at + cast(a.capture_settings ->> 'networkTimeoutSeconds' as integer)
                  * interval '1 second' <= :now
              or a.started_at + a.max_duration_seconds * interval '1 second'
                + case when exists (select 1 from capture_prompts p where p.attempt_id = a.id and p.phase = 'FINAL')
                       then cast(a.capture_settings ->> 'finishGracePeriodSeconds' as integer) * interval '1 second'
                       else interval '0 seconds' end <= :now)))
        """;

    @Query(value = "select a.id from video_capture_attempts a where " + EXPIRED
        + " order by a.created_at, a.id limit :batchSize for update of a skip locked", nativeQuery = true)
    List<UUID> lockExpired(Instant now, int batchSize);

    @Modifying
    @Query(value = """
        update video_capture_attempts a set state = 'FAILED', failure_code = case
            when a.task_deadline_at <= :now then 'TASK_DEADLINE_PASSED'
            when a.state = 'AUTHORIZED' then 'CAMERA_START_FAILED'
            when a.last_activity_at + cast(a.capture_settings ->> 'networkTimeoutSeconds' as integer)
                 * interval '1 second' <= :now then 'ACTIVITY_TIMEOUT'
            else 'CAPTURE_TIMEOUT' end,
            finished_at = :now, updated_at = :now, version = version + 1
         where a.id in (:attemptIds) and
        """ + EXPIRED, nativeQuery = true)
    int expireLocked(Instant now, List<UUID> attemptIds);
}
