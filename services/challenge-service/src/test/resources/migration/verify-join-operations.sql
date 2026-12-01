SET plpgsql.check_asserts = on;
DO $test$
DECLARE
    player uuid := gen_random_uuid();
    other_player uuid := gen_random_uuid();
    request_key uuid := gen_random_uuid();
    hold uuid := gen_random_uuid();
    release_id uuid := gen_random_uuid();
    publication_id uuid;
    challenge uuid;
    other_challenge uuid;
    violated_constraint text;
    attempt uuid;
    phase text;
BEGIN
    SELECT id, challenge_id INTO STRICT publication_id, challenge FROM publication_before;
    ASSERT (SELECT count(*) FROM publication_before b JOIN challenge_creation_operations p ON p = b) = 1;
    ASSERT (SELECT count(*) FROM author_before b JOIN challenge_participants p ON p = b) = 1;
    ASSERT (SELECT count(*) FROM challenge_participants) = 1;

    INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
    VALUES (player, challenge, request_key, 10) RETURNING id INTO attempt;

    ASSERT (SELECT count(*) FROM
        (SELECT id FROM challenge_join_operations UNION ALL SELECT id FROM challenge_creation_operations) ops
        WHERE id = attempt) = 1;
    BEGIN
        UPDATE challenge_join_operations SET id = publication_id WHERE id = attempt;
        RAISE EXCEPTION 'Join accepted an existing publication ID';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        UPDATE challenge_creation_operations SET id = attempt WHERE id = publication_id;
        RAISE EXCEPTION 'Publication accepted an existing join ID';
    EXCEPTION WHEN check_violation THEN NULL;
    END;

    FOREACH phase IN ARRAY ARRAY['PENDING_RESERVE', 'RESERVED', 'RELEASING'] LOOP
        ASSERT (SELECT status FROM challenge_join_operations WHERE id = attempt) = phase;
        BEGIN
            INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
            VALUES (player, challenge, gen_random_uuid(), 10);
            RAISE EXCEPTION 'Second pending attempt accepted during %', phase;
        EXCEPTION WHEN unique_violation THEN NULL;
        END;
        IF phase = 'PENDING_RESERVE' THEN
            UPDATE challenge_join_operations SET status = 'RESERVED', hold_id = hold WHERE id = attempt;
        ELSIF phase = 'RESERVED' THEN
            UPDATE challenge_join_operations SET status = 'RELEASING', release_operation_id = release_id,
                failure_code = 'challenge_full' WHERE id = attempt;
        END IF;
    END LOOP;
    UPDATE challenge_join_operations SET status = 'FAILED' WHERE id = attempt;

    BEGIN
        INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
        VALUES (player, challenge, request_key, 10);
        RAISE EXCEPTION 'Player reused a terminal attempt key';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
    VALUES (player, challenge, gen_random_uuid(), 10), (other_player, challenge, request_key, 10);

    BEGIN
        UPDATE challenge_join_operations SET status = 'CONFIRMED', hold_id = hold
        WHERE user_id = player AND status = 'PENDING_RESERVE';
        RAISE EXCEPTION 'Two attempts shared one hold';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    BEGIN
        UPDATE challenge_join_operations SET status = 'RELEASING', hold_id = gen_random_uuid(),
            release_operation_id = release_id, failure_code = 'challenge_full'
        WHERE user_id = player AND status = 'PENDING_RESERVE';
        RAISE EXCEPTION 'Two attempts shared one release operation';
    EXCEPTION WHEN unique_violation THEN NULL;
    END;
    UPDATE challenge_join_operations SET status = 'CONFIRMED', hold_id = gen_random_uuid()
    WHERE user_id = player AND status = 'PENDING_RESERVE';
    ASSERT (SELECT count(*) FROM challenge_join_operations WHERE user_id = player AND status = 'CONFIRMED') = 1;
    ASSERT (SELECT count(*) FROM challenge_join_operations WHERE user_id = player AND idempotency_key = request_key
        AND amount = 10 AND status = 'FAILED' AND failure_code = 'challenge_full'
        AND hold_id = hold AND release_operation_id = release_id) = 1;

    INSERT INTO challenges (id, creator_user_id, title, mode, stake_amount, min_participants,
                            max_participants, duration_days, start_mode, extension_max_count)
    VALUES (gen_random_uuid(), gen_random_uuid(), 'Second group', 'GROUP', 10, 2, 4, 1, 'WHEN_FULL', 0)
    RETURNING id INTO other_challenge;

    BEGIN
        INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
        VALUES (other_player, other_challenge, request_key, 10);
        RAISE EXCEPTION 'Player reused the same key in another challenge';
    EXCEPTION WHEN unique_violation THEN
        GET STACKED DIAGNOSTICS violated_constraint = CONSTRAINT_NAME;
        ASSERT violated_constraint = 'challenge_join_operations_unique_player_key', violated_constraint;
    END;
    INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
    VALUES (other_player, other_challenge, gen_random_uuid(), 10);
    ASSERT (SELECT count(DISTINCT challenge_id) FROM challenge_join_operations
            WHERE user_id = other_player AND status = 'PENDING_RESERVE') = 2;
END
$test$;
