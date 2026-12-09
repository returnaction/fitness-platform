package io.github.returnaction.fitness.challenge.program.repository;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Сохраняет попытки по ключу игрока и выбирает работу для восстановления. */
public interface JoinOperationRepository extends JpaRepository<ChallengeJoinOperationEntity, UUID> {

    Optional<ChallengeJoinOperationEntity> findByUserIdAndIdempotencyKey(UUID userId, UUID idempotencyKey);

    Optional<ChallengeJoinOperationEntity> findByIdAndUserId(UUID id, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from ChallengeJoinOperationEntity o where o.id = :id")
    ChallengeJoinOperationEntity lockOperation(UUID id);

    @Query(value = """
        select exists(select 1 from challenge_join_operations where user_id = :player and challenge_id = :challenge
          and status in ('PENDING_RESERVE','RESERVED','RELEASING'))
        """, nativeQuery = true)
    boolean hasPending(UUID player, UUID challenge);

    @Modifying
    @Query(value = """
        insert into challenge_join_operations (user_id, challenge_id, idempotency_key, amount, next_attempt_at)
        values (:player, :challenge, :key, :amount, now()) on conflict do nothing
        """, nativeQuery = true)
    int insert(UUID player, UUID challenge, UUID key, long amount);

    @Query(value = """
        select id from challenge_join_operations where next_attempt_at <= clock_timestamp()
        order by next_attempt_at, id limit 100
        """, nativeQuery = true)
    List<UUID> dueOperations();

    /** Возвращает текущее время PostgreSQL, включая время ожидания блокировок. */
    @Query(value = "select clock_timestamp()", nativeQuery = true)
    Instant databaseTime();
}
