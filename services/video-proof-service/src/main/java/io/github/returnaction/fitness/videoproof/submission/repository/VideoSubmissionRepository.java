package io.github.returnaction.fitness.videoproof.submission.repository;

import io.github.returnaction.fitness.videoproof.capture.entity.VideoCaptureAttemptEntity;
import io.github.returnaction.fitness.videoproof.submission.repository.projection.AuthorizationAttemptRow;
import io.github.returnaction.fitness.videoproof.submission.repository.projection.SubmissionStatusRow;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Сохраняет разрешение и результат попытки в БД Video Proof. */
public interface VideoSubmissionRepository extends Repository<VideoCaptureAttemptEntity, UUID> {
    String ATTEMPT = """
        a.id as "attemptId", a.user_id as "userId", a.challenge_id as "challengeId", a.task_id as "taskId",
        a.task_deadline_at as "taskDeadlineAt", a.pending_submission_id as "pendingSubmissionId",
        a.begin_operation_id as "beginOperationId", a.version, a.state,
        a.authorization_block_reason as "authorizationBlockReason"
        """;

    @Query(value = "select " + ATTEMPT + " from video_capture_attempts a where a.id = :attemptId for update",
        nativeQuery = true)
    AuthorizationAttemptRow lockAttempt(UUID attemptId);

    @Query(value = """
        select a.state, s.id as "submissionId", s.authorization_id as "authorizationId",
               s.state as "submissionStatus", s.upload_started_at as "uploadStartedAt",
               s.upload_deadline_at as "uploadDeadlineAt"
          from video_capture_attempts a
          left join video_submissions s on s.capture_attempt_id = a.id
         where a.id = :attemptId and a.user_id = :userId and a.pending_submission_id = :submissionId
           and a.begin_operation_id = :operationId
        """, nativeQuery = true)
    Optional<SubmissionStatusRow> current(UUID attemptId, UUID userId, UUID submissionId, UUID operationId);

    @Modifying
    @Query(value = """
        insert into video_submissions
            (id, capture_attempt_id, authorization_id, user_id, challenge_id, participant_id, task_id,
             task_snapshot, task_snapshot_version, state, task_deadline_at, upload_started_at, upload_deadline_at,
             version, created_at, updated_at)
        values (:id, :attemptId, :authorizationId, :userId, :challengeId, :participantId, :taskId,
                cast(:snapshot as jsonb), 1, :state, :taskDeadlineAt, :startedAt, :deadlineAt, 1, :now, :now)
        """, nativeQuery = true)
    int insert(UUID id, UUID attemptId, UUID authorizationId, UUID userId, UUID challengeId, UUID participantId,
               UUID taskId, String snapshot, String state, Instant taskDeadlineAt, Instant startedAt,
               Instant deadlineAt, Instant now);

    @Modifying
    @Query(value = """
        update video_capture_attempts set state = 'UPLOAD_STARTED', next_authorization_retry_at = null,
               updated_at = :now, version = version + 1
         where id = :attemptId and state = 'SEALED' and authorization_block_reason is null and version = :version
        """, nativeQuery = true)
    int startUpload(UUID attemptId, long version, Instant now);

    @Modifying
    @Query(value = """
        update video_capture_attempts set state = 'FAILED', failure_code = :failureCode, finished_at = :now,
               next_authorization_retry_at = null, updated_at = :now, version = version + 1
         where id = :attemptId and state = 'SEALED' and authorization_block_reason is null and version = :version
        """, nativeQuery = true)
    int deny(UUID attemptId, long version, String failureCode, Instant now);

    @Modifying
    @Query(value = """
        update video_capture_attempts set authorization_block_reason = :reason, next_authorization_retry_at = null,
               updated_at = :now, version = version + 1
         where id = :attemptId and state = 'SEALED' and authorization_block_reason is null and version = :version
        """, nativeQuery = true)
    int block(UUID attemptId, long version, String reason, Instant now);

    @Modifying
    @Query(value = """
        update video_capture_attempts set authorization_block_reason = null, next_authorization_retry_at = :now,
               updated_at = :now, version = version + 1
         where id = :attemptId and state = 'SEALED' and authorization_block_reason = :expectedReason
        """, nativeQuery = true)
    int unblock(UUID attemptId, String expectedReason, Instant now);

    /** UPDATE RETURNING передаёт ровно те попытки, которым эта транзакция перенесла срок. */
    @Query(value = """
        with candidates as (
            select id from video_capture_attempts
             where state = 'SEALED' and authorization_block_reason is null
               and (next_authorization_retry_at is null or next_authorization_retry_at <= :now)
             order by next_authorization_retry_at nulls first, sealed_at, id
             limit :batchSize for update skip locked
        )
        update video_capture_attempts a set next_authorization_retry_at = :retryAt
          from candidates c where a.id = c.id
        returning
        """ + ATTEMPT, nativeQuery = true)
    List<AuthorizationAttemptRow> claim(Instant now, Instant retryAt, int batchSize);
}
