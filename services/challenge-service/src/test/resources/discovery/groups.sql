INSERT INTO challenges (id, creator_user_id, title, mode, status, stake_amount, min_participants,
                        max_participants, duration_days, start_mode, scheduled_start_at, extension_max_count)
SELECT ('00000000-0000-0000-0000-' || lpad(to_hex(n), 12, '0'))::uuid,
       '00000000-0000-0000-0000-000000000100', title, 'GROUP', status, 10, 2,
       capacity, 1, CASE WHEN capacity IS NULL THEN 'AT_SCHEDULE' ELSE 'WHEN_FULL' END,
       CASE WHEN capacity IS NULL THEN now() + interval '1 microsecond' END, 0
FROM (SELECT * FROM (VALUES (1, 'Closed', 'CANCELLED', 3),
             (2, 'Already joined', 'OPEN', 3),
             (3, 'Full', 'OPEN', 2),
             (4, 'One free place', 'OPEN', 2),
             (24, 'Closes between pages', 'OPEN', 3),
             (25, 'Unlimited', 'OPEN', NULL)) AS cases(n, title, status, capacity)
      UNION ALL
      SELECT n, 'Page filler ' || n, 'OPEN', 2 FROM generate_series(5, 23) AS n
) AS groups(n, title, status, capacity);

INSERT INTO challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
SELECT gen_random_uuid(), id, creator_user_id, now(), 1 FROM challenges;

INSERT INTO challenge_participants (id, challenge_id, user_id, joined_at, join_sequence, status)
SELECT gen_random_uuid(), id,
       CASE WHEN title = 'Already joined' THEN '00000000-0000-0000-0000-000000000200'::uuid
            ELSE gen_random_uuid() END, now(), 2,
       CASE WHEN title = 'Already joined' THEN 'JOINED' ELSE 'AWAITING_DECISION' END
FROM challenges WHERE title IN ('Already joined', 'Full', 'Unlimited');

INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
SELECT '00000000-0000-0000-0000-000000000200', id, gen_random_uuid(), stake_amount
FROM challenges WHERE title = 'One free place';
