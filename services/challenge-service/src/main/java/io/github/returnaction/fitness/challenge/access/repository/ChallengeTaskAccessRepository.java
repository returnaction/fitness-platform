package io.github.returnaction.fitness.challenge.access.repository;

import io.github.returnaction.fitness.challenge.access.repository.projection.TaskAccessRow;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Читает условия допуска без загрузки программы и снимков упражнений. */
public interface ChallengeTaskAccessRepository extends Repository<ChallengeEntity, UUID> {

    /** Возвращает пустой результат и для отсутствующего задания, и для чужого турнира. */
    @Query("""
        select challenge.id          as challengeId,
               challenge.status      as challengeStatus,
               participant.status    as participantStatus,
               programDay.opensAt    as opensAt,
               programDay.deadlineAt as deadlineAt
          from ChallengeParticipantEntity participant
          join participant.challenge challenge
          join challenge.days programDay
          join programDay.tasks task
         where participant.userId = :userId
           and task.id = :taskId
        """)
    Optional<TaskAccessRow> findTaskAccess(@Param("userId") UUID userId, @Param("taskId") UUID taskId);
}
