package io.github.returnaction.fitness.coins.stake.repository;

import io.github.returnaction.fitness.coins.stake.entity.CoinHoldEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface CoinHoldRepository extends JpaRepository<CoinHoldEntity, UUID> {

    @Query("""
        SELECT hold.userId
        FROM CoinHoldEntity hold
        WHERE hold.id = :holdId
        """)
    Optional<UUID> findUserIdById(@Param("holdId") UUID holdId);

    @Query(value = """
        SELECT EXISTS (
                SELECT 1
                FROM coin_holds
                WHERE challenge_id = :challenge_id
                        AND user_id = :user_id
                        AND status = 'ACTIVE'
                )""", nativeQuery = true)
    boolean existsActiveHold(@Param("challenge_id") UUID challengeId, @Param("user_id") UUID userId);

    /**
     * Находит резерв по его ID и блокирует строку до конца транзакции возврата.
     * Если такого резерва нет, возвращает пустой Optional.
     */
    @Query(value = """
        SELECT * FROM coin_holds
        WHERE id = :holdId
        FOR UPDATE
        """, nativeQuery = true)
    Optional<CoinHoldEntity> findByIdForUpdate(@Param("holdId") UUID holdId);
}
