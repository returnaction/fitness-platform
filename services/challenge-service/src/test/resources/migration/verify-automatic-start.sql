SET plpgsql.check_asserts = on;
DO $test$
DECLARE
    challenge UUID := gen_random_uuid();
    member UUID := gen_random_uuid();
    command UUID;
    retry_at TIMESTAMPTZ;
    state TEXT;
    allowed BOOLEAN;
BEGIN
    INSERT INTO challenges (id, creator_user_id, title, mode, stake_amount, min_participants,
                            duration_days, start_mode, scheduled_start_at, extension_max_count)
    VALUES (challenge, gen_random_uuid(), 'Scheduled group', 'GROUP', 100, 3, 1, 'AT_SCHEDULE', now(), 0);
    INSERT INTO challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
    SELECT member, id, creator_user_id, now(), 1 FROM challenges WHERE id = challenge;
    ASSERT (SELECT refund_status IS NULL AND refund_operation_id IS NULL AND refund_next_attempt_at IS NULL
            FROM challenge_participants WHERE id = member);
    ASSERT NOT EXISTS (SELECT FROM challenge_participants WHERE refund_status = 'PENDING');

    BEGIN
        UPDATE challenges SET cancellation_reason = 'INSUFFICIENT_PARTICIPANTS' WHERE id = challenge;
        RAISE EXCEPTION 'OPEN challenge accepted a cancellation reason';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    UPDATE challenges SET status = 'CANCELLED' WHERE id = challenge;
    ASSERT (SELECT cancellation_reason IS NULL FROM challenges WHERE id = challenge);
    UPDATE challenges SET cancellation_reason = 'INSUFFICIENT_PARTICIPANTS' WHERE id = challenge;

    -- Проверяем каждое сочетание статуса с наличием и отсутствием UUID и срока.
    FOREACH state IN ARRAY ARRAY[NULL, 'PENDING', 'REFUNDED', 'REVIEW', 'UNKNOWN'] LOOP
        FOREACH command IN ARRAY ARRAY[NULL, gen_random_uuid()] LOOP
            FOREACH retry_at IN ARRAY ARRAY[NULL, clock_timestamp()] LOOP
                allowed := CASE
                    WHEN state IS NULL THEN command IS NULL AND retry_at IS NULL
                    WHEN state = 'PENDING' THEN command IS NOT NULL AND retry_at IS NOT NULL
                    WHEN state IN ('REFUNDED', 'REVIEW') THEN command IS NOT NULL AND retry_at IS NULL
                    ELSE false
                END;
                BEGIN
                    UPDATE challenge_participants
                    SET refund_status = state, refund_operation_id = command, refund_next_attempt_at = retry_at
                    WHERE id = member;
                    ASSERT allowed, 'An invalid refund state was accepted';
                EXCEPTION WHEN check_violation THEN
                    ASSERT NOT allowed, 'A valid refund state was rejected';
                END;
            END LOOP;
        END LOOP;
    END LOOP;
END
$test$;
