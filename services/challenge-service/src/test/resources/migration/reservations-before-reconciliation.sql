INSERT INTO challenge_join_operations
    (user_id, challenge_id, idempotency_key, amount, status, next_attempt_at, hold_id, failure_code)
SELECT gen_random_uuid(), publication.challenge_id, gen_random_uuid(), 10,
       attempts.state, attempts.retry_at, attempts.hold, attempts.reason
FROM publication_before publication
CROSS JOIN (VALUES
    ('PENDING_RESERVE', NULL::timestamptz, NULL::uuid, NULL::text),
    ('PENDING_RESERVE', now() + interval '1 day', NULL, NULL),
    ('RESERVED', NULL, gen_random_uuid(), NULL),
    ('FAILED', NULL, NULL, 'insufficient_coins'),
    ('FAILED', NULL, NULL, 'join_in_progress')
) AS attempts(state, retry_at, hold, reason);

CREATE TEMP TABLE reservations_before AS TABLE challenge_join_operations;
