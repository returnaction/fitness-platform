package io.github.returnaction.fitness.coins.stake.repository;

import io.github.returnaction.fitness.coins.stake.entity.CoinStakeSetEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface CoinStakeSetRepository extends JpaRepository<CoinStakeSetEntity, UUID> {


    /// Вот так бы это было бы записано с помощью JQPL
//    @Lock(LockModeType.PESSIMISTIC_WRITE)
//    @Query("""
//        select s from CoinStakeSetEntity s
//                where s.challengeId = :challengeId""")
//    Optional<CoinStakeSetEntity> findByChallengeIdForUpdate(@Param("challengeId") UUID challengeId);
    /**
     * Находит набор ставок и блокирует его строку до конца текущей транзакции.
     * Если набора ещё нет, возвращает пустой Optional.
     */
    @Query(value = """
            SELECT *
            FROM coin_stake_sets
            WHERE challenge_id = :challenge_id
            FOR UPDATE
        """, nativeQuery = true)
    Optional<CoinStakeSetEntity> findByChallengeIdForUpdate(@Param("challenge_id") UUID challengeId);

    /**
     * Создаёт открытый набор ставок для челленджа, если это первый резерв.
     *
     * @return 1, если строка создана, или 0, если набор уже существовал
     */
    @Modifying
    @Query(value = """
            INSERT INTO coin_stake_sets (challenge_id, state)
            VALUES (:challenge_id, 'OPEN')
            ON CONFLICT (challenge_id) DO NOTHING
        """, nativeQuery = true)
    int insertOpenIfAbsent(@Param("challenge_id") UUID challengeId);
}
