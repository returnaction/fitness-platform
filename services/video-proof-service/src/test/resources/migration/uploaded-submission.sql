-- Снимок 029 до применения changeset 002. У передачи есть init и один фрагмент.
UPDATE video_capture_attempts
SET state = 'COMPLETED', started_at = now(), sealed_at = now(), finished_at = now(),
    finish_operation_id = gen_random_uuid(), begin_operation_id = gen_random_uuid(),
    pending_submission_id = gen_random_uuid(), signed_manifest = 'manifest';

INSERT INTO video_submissions (
    id, capture_attempt_id, authorization_id, user_id, challenge_id, participant_id, task_id,
    task_snapshot, task_snapshot_version, state, task_deadline_at, upload_started_at, upload_deadline_at,
    uploaded_at, version, created_at, updated_at
)
SELECT pending_submission_id, id, gen_random_uuid(), user_id, challenge_id, gen_random_uuid(), task_id,
       '{}', 1, 'UPLOADED', task_deadline_at, now(), task_deadline_at + interval '1 hour', now(), 1, now(), now()
FROM video_capture_attempts;

INSERT INTO video_parts (submission_id, part_number, bucket, object_key, object_version, size_bytes,
                         sha256, storage_completed_from, storage_completed_to, confirmed_at)
SELECT id, part, 'test', part::text, 'v1', 1, sha256('x'::bytea), now(), now(), now()
FROM video_submissions CROSS JOIN (VALUES (-1), (0)) AS parts(part);
