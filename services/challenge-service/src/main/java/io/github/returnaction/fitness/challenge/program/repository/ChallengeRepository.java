package io.github.returnaction.fitness.challenge.program.repository;

import io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeDayEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Сохраняет челлендж, читает программу и список доступных групп, блокирует группу при вступлении.
 */
public interface ChallengeRepository extends JpaRepository<ChallengeEntity, UUID> {

    /**
     * Возвращает публичные открытые челленджи, в которые игрок может вступить.
     * Челленджи, в которых игрок уже участвует, пропускаются.
     * В группе должно быть свободное место. Если старт назначен на конкретное время,
     * челлендж попадает в список только до этого времени.
     */
    @Query("""
        select c.id, c.title, c.mode, c.stakeAmount,
               count(p), c.maxParticipants, c.startMode, c.scheduledStartAt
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


}
