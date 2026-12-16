-- Синтетические снимки строк в отдельной тестовой транзакции. Проверяем ограничения,
-- а не допустимость переходов между снимками в будущем сервисе.
CREATE FUNCTION pg_temp.reject_write(command text, expected text DEFAULT '23514')
RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    EXECUTE command;
    RAISE EXCEPTION 'Ожидался SQLSTATE % для %', expected, command;
EXCEPTION WHEN integrity_constraint_violation THEN
    IF SQLSTATE <> expected THEN
        RAISE;
    END IF;
END
$$;

DO $test$
DECLARE
    player_a uuid := gen_random_uuid();
    player_b uuid := gen_random_uuid();
    device_a uuid := gen_random_uuid();
    second_device_a uuid := gen_random_uuid();
    device_b uuid := gen_random_uuid();
    task_a uuid := gen_random_uuid();
    task_b uuid := gen_random_uuid();
    same_key uuid := gen_random_uuid();
    digest bytea := repeat('a', 32)::bytea;
    capture_only_codes CONSTANT text[] := ARRAY[
        'CAMERA_START_FAILED', 'CAMERA_INTERRUPTED', 'MICROPHONE_INTERRUPTED', 'APP_BACKGROUNDED',
        'SCREEN_LOCKED', 'INSUFFICIENT_STORAGE', 'DEVICE_OVERHEATED', 'NETWORK_TIMEOUT',
        'CAPTURE_TIMEOUT', 'ACTIVITY_TIMEOUT', 'INITIAL_PROMPT_TIMEOUT', 'COMMITMENT_CONFLICT'
    ];
    code text;
BEGIN
    INSERT INTO trusted_capture_devices (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
    VALUES (device_a, player_a, 'key-a', digest, 'ACTIVE', 'LOCAL', now()),
           (device_b, player_b, 'key-b', repeat('b', 32)::bytea, 'ACTIVE', 'STRICT', now());

    PERFORM pg_temp.reject_write('UPDATE trusted_capture_devices SET id = (SELECT id FROM trusted_capture_devices LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write($$UPDATE trusted_capture_devices SET key_fingerprint = repeat('a', 32)::bytea$$, '23505');
    PERFORM pg_temp.reject_write($$UPDATE trusted_capture_devices SET status = 'UNKNOWN'$$);
    PERFORM pg_temp.reject_write($$UPDATE trusted_capture_devices SET attestation_mode = 'UNKNOWN'$$);
    PERFORM pg_temp.reject_write('UPDATE trusted_capture_devices SET attestation_mode = NULL', '23502');
    PERFORM pg_temp.reject_write('UPDATE trusted_capture_devices SET revoked_at = now()');
    PERFORM pg_temp.reject_write($$UPDATE trusted_capture_devices SET status = 'REVOKED'$$);

    INSERT INTO device_registration_challenges (id, user_id, idempotency_key, challenge, created_at, expires_at)
    SELECT gen_random_uuid(), user_id, same_key, digest, now(), now() + interval '1 minute'
    FROM trusted_capture_devices;

    PERFORM pg_temp.reject_write('UPDATE device_registration_challenges SET id = (SELECT id FROM device_registration_challenges LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE device_registration_challenges SET user_id = (SELECT user_id FROM device_registration_challenges LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write($$UPDATE device_registration_challenges SET challenge = repeat('a', 31)::bytea$$);
    PERFORM pg_temp.reject_write($$UPDATE device_registration_challenges SET challenge = repeat('a', 33)::bytea$$);
    PERFORM pg_temp.reject_write('UPDATE device_registration_challenges SET expires_at = created_at');
    PERFORM pg_temp.reject_write('UPDATE device_registration_challenges SET consumed_at = now()');
    PERFORM pg_temp.reject_write('UPDATE device_registration_challenges SET device_id = (SELECT id FROM trusted_capture_devices LIMIT 1)');
    PERFORM pg_temp.reject_write('UPDATE device_registration_challenges SET consumed_at = now(), device_id = gen_random_uuid()', '23503');
    UPDATE device_registration_challenges c SET consumed_at = now(), device_id = d.id
    FROM trusted_capture_devices d WHERE c.user_id = d.user_id;

    -- Ключи и активная попытка принадлежат игроку, даже если он сменил устройство.
    INSERT INTO trusted_capture_devices (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
    VALUES (second_device_a, player_a, 'key-a2', repeat('c', 32)::bytea, 'ACTIVE', 'LOCAL', now());

    -- У первого игрока два разных задания и два NULL в finish_operation_id.
    INSERT INTO video_capture_attempts (
        id, user_id, challenge_id, task_id, device_id, start_operation_id, state, max_duration_seconds,
        fragment_duration_seconds, capture_settings, task_deadline_at, last_activity_at, version, created_at, updated_at
    )
    SELECT gen_random_uuid(), player, gen_random_uuid(), task, device, operation, 'AUTHORIZED', 600,
           10, '{}', now() + interval '1 hour', now(), 1, now(), now()
    FROM (VALUES (player_a, task_a, device_a, same_key),
                 (player_b, task_a, device_b, same_key),
                 (player_a, task_b, second_device_a, gen_random_uuid())) AS input(player, task, device, operation);

    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET id = (SELECT id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET start_operation_id = (SELECT start_operation_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET device_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET task_id = (SELECT task_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET version = 0');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET max_duration_seconds = 0');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET fragment_duration_seconds = 0');
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'CREATED'$$);
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET started_at = now()');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET finished_at = now()');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET finish_operation_id = gen_random_uuid()');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET pending_submission_id = gen_random_uuid()');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET begin_operation_id = gen_random_uuid()');
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET signed_manifest = 'manifest'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET failure_code = 'CAMERA_START_FAILED'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'ABORTED'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'FAILED', finished_at = now()$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'CAPTURING'$$);
    UPDATE video_capture_attempts SET state = 'CAPTURING', started_at = now();
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET task_id = (SELECT task_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'SEALED'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'UPLOAD_STARTED'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'COMPLETED', finished_at = now()$$);
    FOREACH code IN ARRAY ARRAY['TASK_NOT_FOUND', 'TASK_UNAVAILABLE', 'INTEGRITY_CHECK_FAILED', 'UPLOAD_DEADLINE_PASSED'] LOOP
        PERFORM pg_temp.reject_write(format(
            $$UPDATE video_capture_attempts SET state = 'FAILED', finished_at = now(), failure_code = %L$$, code));
    END LOOP;

    INSERT INTO capture_prompts (id, attempt_id, phase, action, issued_at, completed_at)
    SELECT gen_random_uuid(), id, 'INITIAL', 'BLINK_TWICE', now(), now() FROM video_capture_attempts;
    INSERT INTO capture_prompts (id, attempt_id, phase, action, issued_at)
    SELECT gen_random_uuid(), id, 'FINAL', 'TURN_HEAD_LEFT', now() FROM video_capture_attempts;
    PERFORM pg_temp.reject_write('UPDATE capture_prompts SET id = (SELECT id FROM capture_prompts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write($$UPDATE capture_prompts SET phase = 'INITIAL'$$, '23505');
    PERFORM pg_temp.reject_write('UPDATE capture_prompts SET attempt_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write($$UPDATE capture_prompts SET phase = 'UNKNOWN' WHERE phase = 'FINAL'$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_prompts SET action = 'UNKNOWN'$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_prompts SET completed_at = issued_at - interval '1 microsecond'$$);
    UPDATE capture_prompts SET action = CASE phase WHEN 'INITIAL' THEN 'TURN_HEAD_RIGHT' ELSE 'RAISE_OPEN_PALM' END;

    INSERT INTO capture_commitments (attempt_id, part_number, size_bytes, duration_ms, sha256,
                                     previous_commitment_hash, commitment_hash, signature, received_at)
    SELECT id, part, 1, duration, digest, previous_hash, digest, 'signature', now()
    FROM video_capture_attempts CROSS JOIN (VALUES (-1, 0, NULL), (0, 1, digest)) AS parts(part, duration, previous_hash);
    PERFORM pg_temp.reject_write('INSERT INTO capture_commitments SELECT * FROM capture_commitments LIMIT 1', '23505');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET attempt_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET part_number = -2 WHERE part_number = 0');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET size_bytes = 0');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET duration_ms = 1 WHERE part_number = -1');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET duration_ms = 0 WHERE part_number = 0');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET previous_commitment_hash = sha256 WHERE part_number = -1');
    PERFORM pg_temp.reject_write('UPDATE capture_commitments SET previous_commitment_hash = NULL WHERE part_number = 0');
    PERFORM pg_temp.reject_write($$UPDATE capture_commitments SET previous_commitment_hash = 'bad' WHERE part_number = 0$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_commitments SET previous_commitment_hash = repeat('a', 33)::bytea WHERE part_number = 0$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_commitments SET sha256 = 'bad'$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_commitments SET sha256 = repeat('a', 33)::bytea$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_commitments SET commitment_hash = 'bad'$$);
    PERFORM pg_temp.reject_write($$UPDATE capture_commitments SET commitment_hash = repeat('a', 33)::bytea$$);

    UPDATE video_capture_attempts
    SET state = 'SEALED', sealed_at = now(), signed_manifest = 'manifest',
        finish_operation_id = CASE WHEN task_id = task_a THEN same_key ELSE gen_random_uuid() END,
        pending_submission_id = gen_random_uuid(), begin_operation_id = gen_random_uuid();
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET task_id = (SELECT task_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET finish_operation_id = (SELECT finish_operation_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET pending_submission_id = (SELECT pending_submission_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET begin_operation_id = (SELECT begin_operation_id FROM video_capture_attempts LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET started_at = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET finish_operation_id = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET signed_manifest = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET pending_submission_id = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET begin_operation_id = NULL');
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'ABORTED', finished_at = now()$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'CAPTURING'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET authorization_block_reason = 'UNKNOWN'$$);
    UPDATE video_capture_attempts SET next_authorization_retry_at = now();
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'UPLOAD_STARTED'$$);
    FOREACH code IN ARRAY ARRAY['OPERATION_ID_CONFLICT', 'UPLOAD_ALREADY_STARTED', 'INVALID_AUTHORIZATION_RESPONSE',
                                'INVALID_REQUEST', 'SERVICE_ACCESS_DENIED'] LOOP
        UPDATE video_capture_attempts SET authorization_block_reason = code, next_authorization_retry_at = NULL;
        PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET next_authorization_retry_at = now()');
        PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET state = 'UPLOAD_STARTED'$$);
    END LOOP;
    UPDATE video_capture_attempts SET authorization_block_reason = NULL, next_authorization_retry_at = now();
    UPDATE video_capture_attempts SET state = 'UPLOAD_STARTED', next_authorization_retry_at = NULL;
    PERFORM pg_temp.reject_write('UPDATE video_capture_attempts SET task_id = (SELECT task_id FROM video_capture_attempts LIMIT 1)', '23505');

    INSERT INTO video_submissions (
        id, capture_attempt_id, authorization_id, user_id, challenge_id, participant_id, task_id,
        task_snapshot, task_snapshot_version, state, task_deadline_at, upload_started_at, upload_deadline_at,
        version, created_at, updated_at
    )
    SELECT pending_submission_id, id, gen_random_uuid(), user_id, challenge_id, gen_random_uuid(), task_id,
           '{}', 1, 'UPLOADING', task_deadline_at, now(), task_deadline_at + interval '1 hour', 1, now(), now()
    FROM video_capture_attempts;
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET id = (SELECT id FROM video_submissions LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET capture_attempt_id = (SELECT capture_attempt_id FROM video_submissions LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET authorization_id = (SELECT authorization_id FROM video_submissions LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET capture_attempt_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET version = 0');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET upload_started_at = task_deadline_at');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET upload_deadline_at = task_deadline_at');
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET state = 'UNKNOWN'$$);
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET next_verification_at = now()');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET uploaded_at = now()');
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET failed_at = now()');
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET failure_code = 'INTEGRITY_CHECK_FAILED'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET state = 'UPLOADED'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET state = 'FAILED', failed_at = now()$$);
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET state = 'FAILED', failure_code = 'INTEGRITY_CHECK_FAILED'$$);
    UPDATE video_submissions SET state = 'VERIFYING';
    UPDATE video_submissions SET next_verification_at = now();
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET state = 'UPLOADED', uploaded_at = now()$$);
    UPDATE video_submissions SET state = 'FAILED', next_verification_at = NULL, failed_at = now(),
                                 failure_code = 'UPLOAD_DEADLINE_PASSED';
    PERFORM pg_temp.reject_write('UPDATE video_submissions SET task_id = (SELECT task_id FROM video_submissions LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write($$UPDATE video_submissions SET failure_code = 'UNKNOWN'$$);
    UPDATE video_submissions SET failure_code = 'INTEGRITY_CHECK_FAILED';
    UPDATE video_submissions SET state = 'UPLOADED', failed_at = NULL, failure_code = NULL,
                                 uploaded_at = upload_deadline_at + interval '1 second';

    INSERT INTO video_parts (submission_id, part_number, bucket, object_key, object_version, size_bytes,
                             sha256, storage_completed_from, storage_completed_to, confirmed_at)
    SELECT id, part, id::text, part::text, 'v1', 1, digest, now(), now(), now()
    FROM video_submissions CROSS JOIN (VALUES (-1), (0)) AS parts(part);
    PERFORM pg_temp.reject_write('UPDATE video_parts SET part_number = 0', '23505');
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET object_key = 'same-key'$$, '23505');
    PERFORM pg_temp.reject_write('UPDATE video_parts SET submission_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write('UPDATE video_parts SET part_number = -2 WHERE part_number = -1');
    PERFORM pg_temp.reject_write('UPDATE video_parts SET size_bytes = 0');
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET sha256 = 'bad'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET sha256 = repeat('a', 33)::bytea$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET object_version = ''$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET object_version = '   '$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET object_version = E'\t'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET object_version = E'\tnull\r'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET object_version = ' null '$$);
    PERFORM pg_temp.reject_write($$UPDATE video_parts SET storage_completed_from = storage_completed_to + interval '1 microsecond'$$);

    -- Частичная уникальность не включает конечные состояния. Запрет пересъёмки после
    -- фиксации требует отдельной проверки сервисом и не подменяется этим индексом.
    UPDATE video_capture_attempts SET state = 'COMPLETED', finished_at = now();

    INSERT INTO video_processing_jobs (id, submission_id, next_dispatch_at, created_at, updated_at)
    SELECT gen_random_uuid(), id, now(), now(), now() FROM video_submissions;
    IF EXISTS (SELECT FROM video_processing_jobs WHERE state <> 'PENDING' OR attempt_count <> 0) THEN
        RAISE EXCEPTION 'Задача должна начинаться в PENDING без попыток';
    END IF;
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET id = (SELECT id FROM video_processing_jobs LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET submission_id = (SELECT id FROM video_submissions LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET submission_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write($$UPDATE video_processing_jobs SET state = 'UNKNOWN'$$);
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 1');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET lease_until = now()');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET next_dispatch_at = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET next_attempt_at = now()');
    PERFORM pg_temp.reject_write($$UPDATE video_processing_jobs SET last_error_code = 'TIMEOUT'$$);

    UPDATE video_processing_jobs SET state = 'RUNNING', attempt_count = 1, next_dispatch_at = NULL, lease_until = now();
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 0');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 6');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET lease_until = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET next_dispatch_at = now()');

    UPDATE video_processing_jobs SET state = 'RETRY_WAIT', attempt_count = 4, lease_until = NULL,
                                     next_dispatch_at = now(), next_attempt_at = now(), last_error_code = 'TIMEOUT';
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 5');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET next_dispatch_at = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET next_attempt_at = NULL');
    PERFORM pg_temp.reject_write($$UPDATE video_processing_jobs SET next_attempt_at = next_dispatch_at + interval '1 microsecond'$$);
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET last_error_code = NULL');
    PERFORM pg_temp.reject_write($$UPDATE video_processing_jobs SET last_error_code = '   '$$);

    UPDATE video_processing_jobs SET state = 'RECONCILING', attempt_count = 5;
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 4');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET next_attempt_at = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET last_error_code = NULL');
    UPDATE video_processing_jobs SET state = 'BLOCKED', next_attempt_at = NULL, next_dispatch_at = NULL;
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET last_error_code = NULL');
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 0');
    UPDATE video_processing_jobs SET state = 'SUCCEEDED', last_error_code = NULL;
    PERFORM pg_temp.reject_write('UPDATE video_processing_jobs SET attempt_count = 0');

    INSERT INTO video_assets (id, submission_id, object_key, object_version, size_bytes, sha256, duration_ms, created_at)
    SELECT gen_random_uuid(), submission_id, 'v1/playback/' || id || '/5.mp4', 'v1', 1, digest, 1, now()
    FROM video_processing_jobs;
    PERFORM pg_temp.reject_write('UPDATE video_assets SET id = (SELECT id FROM video_assets LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_assets SET submission_id = (SELECT id FROM video_submissions LIMIT 1)', '23505');
    PERFORM pg_temp.reject_write('UPDATE video_assets SET submission_id = gen_random_uuid()', '23503');
    PERFORM pg_temp.reject_write($$UPDATE video_assets SET object_key = '   '$$);
    PERFORM pg_temp.reject_write($$UPDATE video_assets SET object_version = ''$$);
    PERFORM pg_temp.reject_write($$UPDATE video_assets SET object_version = E'\tnull\r'$$);
    PERFORM pg_temp.reject_write('UPDATE video_assets SET size_bytes = 0');
    PERFORM pg_temp.reject_write('UPDATE video_assets SET duration_ms = 0');
    PERFORM pg_temp.reject_write($$UPDATE video_assets SET sha256 = repeat('a', 31)::bytea$$);
    PERFORM pg_temp.reject_write($$UPDATE video_assets SET sha256 = repeat('a', 33)::bytea$$);
    INSERT INTO video_proof_outbox (event_id, event_type, schema_version, aggregate_id, payload,
                                    created_at, submission_id, generation)
    SELECT gen_random_uuid(), 'video.ready', 1, submission_id, '{"assetGeneration":1}', now(), submission_id, 1
      FROM video_assets;
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET generation = NULL$$);
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET submission_id = NULL$$);
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET aggregate_id = gen_random_uuid()$$);
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET generation = 2$$);
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET payload = '{}'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET generation = 0, payload = '{"assetGeneration":0}'$$);
    PERFORM pg_temp.reject_write($$UPDATE video_proof_outbox SET schema_version = 0$$);
    PERFORM pg_temp.reject_write($$INSERT INTO video_proof_outbox
        SELECT gen_random_uuid(), event_type, schema_version, aggregate_id, payload, created_at,
               published_at, submission_id, generation FROM video_proof_outbox$$, '23505');
    INSERT INTO video_proof_outbox
        SELECT gen_random_uuid(), 'video.upload_failed', 1, submission_id, '{}', now(), NULL, submission_id, 1
          FROM video_assets CROSS JOIN generate_series(1, 2);

    UPDATE video_capture_attempts SET task_id = task_a;
    FOREACH code IN ARRAY ARRAY['TASK_NOT_FOUND', 'TASK_UNAVAILABLE', 'INTEGRITY_CHECK_FAILED',
                                'UPLOAD_DEADLINE_PASSED', 'TASK_DEADLINE_PASSED'] LOOP
        UPDATE video_capture_attempts SET state = 'FAILED', failure_code = code;
    END LOOP;
    PERFORM pg_temp.reject_write($$UPDATE video_capture_attempts SET failure_code = 'UNKNOWN'$$);
    FOREACH code IN ARRAY capture_only_codes LOOP
        PERFORM pg_temp.reject_write(format('UPDATE video_capture_attempts SET failure_code = %L', code));
    END LOOP;
    -- Дедлайн может истечь как при записи, так и при запросе разрешения после фиксации.
    UPDATE video_capture_attempts SET failure_code = 'TASK_DEADLINE_PASSED',
                                      sealed_at = NULL, signed_manifest = NULL, finish_operation_id = NULL,
                                      pending_submission_id = NULL, begin_operation_id = NULL;
    FOREACH code IN ARRAY capture_only_codes LOOP
        UPDATE video_capture_attempts SET failure_code = code;
    END LOOP;
    UPDATE video_capture_attempts SET state = 'ABORTED', failure_code = NULL;
    UPDATE trusted_capture_devices SET status = 'REVOKED', revoked_at = now();
END
$test$;
