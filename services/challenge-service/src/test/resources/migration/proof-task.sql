-- Открытое задание для проверки обновления схемы 007 и обоих вызовов gRPC.
TRUNCATE challenges CASCADE;

INSERT INTO challenges (id, creator_user_id, title, mode, status, stake_amount, min_participants,
                        max_participants, duration_days, start_mode, started_at, extension_max_count, next_join_sequence)
VALUES ('33333333-3333-4333-8333-333333333333', '11111111-1111-4111-8111-111111111111',
        'Test group', 'GROUP', 'ACTIVE', 10, 2, 4, 1, 'WHEN_FULL', now() - interval '1 hour', 0, 3);

INSERT INTO challenge_participants (id, challenge_id, user_id, status, joined_at, join_sequence)
SELECT gen_random_uuid(), id, creator_user_id, 'ACTIVE', started_at, 1 FROM challenges
UNION ALL
SELECT gen_random_uuid(), id, gen_random_uuid(), 'ACTIVE', started_at, 2 FROM challenges;

INSERT INTO challenge_days (id, challenge_id, day_number, opens_at, deadline_at)
SELECT gen_random_uuid(), id, 1, started_at, started_at + interval '1 day' FROM challenges;

INSERT INTO challenge_tasks (id, challenge_day_id, position, exercise_id, variation_id, target_value,
                             target_snapshot, exercise_snapshot)
SELECT '22222222-2222-4222-8222-222222222222', id, 1, 2, 2, 10,
       '{"metric":"REPETITIONS","value":10,"unit":"REP"}',
       '{"schemaVersion":1,"exerciseId":2,"variationId":2,"exerciseName":"Push-ups",
         "variationName":"Standard","description":"Standard push-ups.","instructions":"Keep your body straight.",
         "target":{"metric":"REPETITIONS","value":10,"unit":"REP"}}'
FROM challenge_days;
