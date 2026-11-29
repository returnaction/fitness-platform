package io.github.returnaction.fitness.coins.stake.repository;

import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface CoinStakeOperationRepository extends JpaRepository<CoinStakeOperationEntity, CoinStakeOperationId> {

    /**
     * Сохраняет результат команды резервирования или возврата.
     * При повторе сохраняется первый записанный результат.
     *
     * @return 1, если запись создана, или 0, если запись уже была
     */
    @Modifying
    @Query(value = """
        INSERT INTO coin_stake_operations (kind, id, challenge_id, request_hash, result)
        VALUES (:kind, :operationId, :challengeId, :requestHash, CAST(:result AS jsonb))
        ON CONFLICT (kind, id) DO NOTHING
        """, nativeQuery = true)
    int insertResultIfAbsent(@Param("kind") String kind,
                             @Param("operationId") UUID operationId,
                             @Param("challengeId") UUID challengeId,
                             @Param("requestHash") byte[] requestHash,
                             @Param("result") String result);
}
