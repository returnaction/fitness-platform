package io.github.returnaction.fitness.challenge.program.repository;

import io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinedChallenge;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeDayEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Сохраняет челлендж, читает программу и список доступных групп, блокирует группу при вступлении.
 */
public interface ChallengeRepository extends JpaRepository<ChallengeEntity, UUID> {

    /**
     * Возвращает ID открытых турниров AT_SCHEDULE, у которых уже наступило время старта.
     * Начинает с ID после последнего проверенного, а в конце списка переходит к началу.
     */
    @Transactional(readOnly = true, timeout = 3)
    @Query("""
        select c.id from ChallengeEntity c
        where c.status = OPEN and c.startMode = AT_SCHEDULE and c.scheduledStartAt <= :now
        order by case when c.id > :lastCheckedId then 0 else 1 end, c.id
        """)
    List<UUID> findChallengesReadyToStartAtSchedule(Instant now, UUID lastCheckedId, Limit limit);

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


    /**
     * Возвращает челленджи, в которых участвует игрок, включая созданные им самим.
     * В список попадают открытые, идущие и отменённые из-за недобора публичные челленджи.
     * Если игрок выбыл, он всё ещё видит челлендж до его завершения.
     * <p>
     * В запросе mine — запись самого игрока. Из неё берём его статус.
     * Через p считаем всех участников того же челленджа, включая автора.
     * Например, в полной дуэли оба игрока увидят 2 участников.
     *
     * @param user   ID игрока, который открыл список
     * @param cursor ID последнего челленджа с предыдущей страницы или null для первой
     * @param limit  сколько строк прочитать. Сервис запрашивает на одну больше,
     *               чтобы узнать, есть ли следующая страница
     * @return челленджи игрока в порядке возрастания их ID
     */
    @Query("""
        select c.id, c.title, c.mode, c.status, mine.status, c.stakeAmount,
               count(p), c.maxParticipants, c.startMode, c.scheduledStartAt,
               case when c.creatorUserId = :user then true else false end,
               case when c.cancellationReason = INSUFFICIENT_PARTICIPANTS then true else false end, mine.refundStatus
        from ChallengeParticipantEntity mine
        join mine.challenge c
        join ChallengeParticipantEntity p on p.challenge = c
        where mine.userId = :user
          and mine.status in (JOINED, ACTIVE, AWAITING_DECISION, ELIMINATED)
          and c.visibility = PUBLIC
          and (c.status in (OPEN, ACTIVE) or c.cancellationReason = INSUFFICIENT_PARTICIPANTS)
          and (cast(:cursor as uuid) is null or c.id > :cursor)
        group by c.id, c.title, c.mode, c.status, mine.status, c.stakeAmount,
                 c.maxParticipants, c.startMode, c.scheduledStartAt, c.creatorUserId, c.cancellationReason, mine.refundStatus
        order by c.id
        """)
    List<JoinedChallenge> findJoined(@Param("user") UUID user, @Param("cursor") UUID cursor, Limit limit);

    /**
     * Читает полную упорядоченную программу, включая дни без заданий.
     */
    @Query("""
        select d from ChallengeDayEntity d left join fetch d.tasks
        where d.challenge.id = :id order by d.dayNumber
        """)
    List<ChallengeDayEntity> findProgram(UUID id);

    /** Блокирует турнир при вступлении. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ChallengeEntity c where c.id = :id")
    Optional<ChallengeEntity> lockById(UUID id);

    /** Блокирует турнир для планировщика и ждёт до секунды, если строка занята. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "1000"))
    @Query("select c from ChallengeEntity c where c.id = :id")
    Optional<ChallengeEntity> lockForScheduledStart(UUID id);
}
