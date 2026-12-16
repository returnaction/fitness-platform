-- Снимок двух завершённых передач 029 до установки 003. Только одна передача опоздала.
UPDATE video_capture_attempts
   SET state = 'FAILED',
       failure_code = CASE WHEN id = (SELECT id FROM video_capture_attempts ORDER BY id LIMIT 1)
                           THEN 'UPLOAD_DEADLINE_PASSED' ELSE 'INTEGRITY_CHECK_FAILED' END,
       started_at = now() - interval '3 hours', sealed_at = now() - interval '3 hours', finished_at = now(),
       task_deadline_at = now() - interval '2 hours',
       finish_operation_id = gen_random_uuid(), begin_operation_id = gen_random_uuid(),
       pending_submission_id = gen_random_uuid(), signed_manifest = 'manifest';

INSERT INTO video_submissions (
    id, capture_attempt_id, authorization_id, user_id, challenge_id, participant_id, task_id,
    task_snapshot, task_snapshot_version, state, task_deadline_at, upload_started_at,
    upload_deadline_at, failed_at, failure_code, version, created_at, updated_at)
SELECT pending_submission_id, id, gen_random_uuid(), user_id, challenge_id, gen_random_uuid(),
       task_id, '{}', 1, state, task_deadline_at, sealed_at, task_deadline_at + interval '1 hour',
       finished_at, failure_code, 2, sealed_at, finished_at
FROM video_capture_attempts;
