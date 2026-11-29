package io.github.returnaction.fitness.coins.stake.repository;

import io.github.returnaction.fitness.coins.stake.entity.CoinHoldEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface CoinHoldRepository extends JpaRepository<CoinHoldEntity, UUID> {

    @Query(value = """
        SELECT EXISTS (
                SELECT 1
                FROM coin_holds
                WHERE challenge_id = :challenge_id
                        AND user_id = :user_id
                        AND status = 'ACTIVE'
                )""", nativeQuery = true)
    boolean existsActiveHold(@Param("challenge_id") UUID challengeId, @Param("user_id") UUID userId);
}
