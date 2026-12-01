INSERT INTO challenges (id, creator_user_id, title, mode, stake_amount, min_participants,
                        max_participants, duration_days, start_mode, extension_max_count, next_join_sequence)
VALUES (gen_random_uuid(), gen_random_uuid(), 'Published group', 'GROUP', 10, 2, 4, 1, 'WHEN_FULL', 0, 2);

INSERT INTO challenge_creation_operations (id, creator_user_id, idempotency_key, request_fingerprint,
                                           challenge_id, publication_payload, state, hold_id)
SELECT gen_random_uuid(), creator_user_id, gen_random_uuid(), 'fingerprint', id, '{}', 'SUCCEEDED', gen_random_uuid()
FROM challenges;

INSERT INTO challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
SELECT gen_random_uuid(), id, creator_user_id, now(), 1 FROM challenges;

CREATE TEMP TABLE author_before AS TABLE challenge_participants;
CREATE TEMP TABLE publication_before AS TABLE challenge_creation_operations;
