package io.github.returnaction.fitness.challenge.discovery.repository;

import io.github.returnaction.fitness.challenge.discovery.repository.projection.MyTaskRow;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Читает участия, расписание и задания открытых дней одним запросом. */
public interface MyTasksRepository extends Repository<ChallengeEntity, UUID> {

    /**
     * Возвращает задания открытых дней в порядке срока, турнира и позиции.
     * Границы PostgreSQL имеют точность микросекунды. Для сравнения отбрасываем
     * остаток наносекунд до привязки JDBC, иначе драйвер может округлить время вверх.
     */
    @Query("""
        select challenge.id          as challengeId,
               challenge.title       as challengeTitle,
               programDay.dayNumber  as dayNumber,
               programDay.opensAt    as opensAt,
               programDay.deadlineAt as deadlineAt,
               task                  as task
          from ChallengeParticipantEntity participant
          join participant.challenge challenge
          join challenge.days programDay
          join programDay.tasks task
         where participant.userId = :playerId
           and participant.status in (ACTIVE, AWAITING_DECISION)
           and challenge.status = ACTIVE
           and programDay.opensAt <= :#{#now.truncatedTo(T(java.time.temporal.ChronoUnit).MICROS)}
           and :#{#now.truncatedTo(T(java.time.temporal.ChronoUnit).MICROS)} < programDay.deadlineAt
           and not
        """ + TaskProgressRepository.MISSED_PREVIOUS_TASK + """
           and not exists (select 1
        """ + TaskProgressRepository.OPEN_APPEALS + """
               and proof.decidedAt <= :appealCutoff)
         order by programDay.deadlineAt, challenge.id, task.position
        """)
    List<MyTaskRow> findCurrentTasks(@Param("playerId") UUID playerId,
                                     @Param("now") Instant now,
                                     @Param("appealCutoff") Instant appealCutoff);
}
