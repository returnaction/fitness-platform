package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeDayEntity;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

/**
 * Сохраняет сам челлендж после того, как Coins подтвердил резерв ставки автора.
 */
public interface ChallengeRepository extends JpaRepository<ChallengeEntity, UUID> {

    /** Читает полную упорядоченную программу, включая дни без заданий. */
    @Query("""
        select d from ChallengeDayEntity d left join fetch d.tasks
        where d.challenge.id = :id order by d.dayNumber
        """)
    List<ChallengeDayEntity> findProgram(UUID id);

    /** Сериализует решения о месте и выдачу следующего номера участия. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ChallengeEntity c where c.id = :id")
    Optional<ChallengeEntity> lockForJoin(UUID id);

    /** Отбирает доступные группы по составу и времени базы до ограничения размера страницы. */
    @Query("""
        select new io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge(
            c.id, c.title, c.mode, c.stakeAmount, count(p), c.maxParticipants, c.startMode, c.scheduledStartAt)
        from ChallengeEntity c join ChallengeParticipantEntity p on p.challenge = c
        where c.visibility = PUBLIC and c.status = OPEN
          and (c.startMode <> AT_SCHEDULE or instant < c.scheduledStartAt)
          and (cast(:cursor as uuid) is null or c.id > :cursor)
          and not exists (select mine.id from ChallengeParticipantEntity mine
                          where mine.challenge = c and mine.userId = :player)
        group by c.id, c.title, c.mode, c.stakeAmount, c.maxParticipants, c.startMode, c.scheduledStartAt
        having c.maxParticipants is null or count(p) < c.maxParticipants
        order by c.id
        """)
    List<JoinableChallenge> findJoinable(@Param("player") UUID player, @Param("cursor") UUID cursor, Limit limit);
}
