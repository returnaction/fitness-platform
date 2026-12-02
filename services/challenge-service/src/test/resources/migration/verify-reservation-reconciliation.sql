SET plpgsql.check_asserts = on;
DO $test$
BEGIN
    ASSERT (SELECT count(*) FROM challenge_join_operations) = 4;
    ASSERT (SELECT count(*) FROM reservations_before b JOIN challenge_join_operations o USING (id)
        WHERE b.status = 'PENDING_RESERVE' AND b.next_attempt_at IS NULL
          AND o.next_attempt_at > o.created_at AND o.next_attempt_at <= clock_timestamp()
          AND (to_jsonb(o) - 'next_attempt_at' - 'updated_at') =
              (to_jsonb(b) - 'next_attempt_at' - 'updated_at')) = 1;
    ASSERT (SELECT count(*) FROM reservations_before b JOIN challenge_join_operations o USING (id)
        WHERE (b.status <> 'PENDING_RESERVE' OR b.next_attempt_at IS NOT NULL)
          AND to_jsonb(o) = to_jsonb(b)) = 3;
END
$test$;
