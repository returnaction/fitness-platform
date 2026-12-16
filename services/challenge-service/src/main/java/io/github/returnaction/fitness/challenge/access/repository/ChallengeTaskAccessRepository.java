package io.github.returnaction.fitness.challenge.access.repository;

import io.github.returnaction.fitness.challenge.access.repository.projection.TaskAccessRow;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Читает условия допуска без загрузки программы и снимков упражнений. */
public interface ChallengeTaskAccessRepository extends Repository<ChallengeEntity, UUID> {

    /** Учитывает пропуск срока ещё до фиксации выбытия фоновым обработчиком. */
    interface CameraAccess extends TaskAccessRow {
        boolean getMissedPreviousTask();
        Instant getFirstAppealDecisionAt();
    }

    /** Возвращает пустой результат и для отсутствующего задания, и для чужого турнира. */
    @Query("""
        select challenge.id          as challengeId,
               challenge.status      as challengeStatus,
               participant.status    as participantStatus,
               programDay.opensAt    as opensAt,
               programDay.deadlineAt as deadlineAt,
        """ + TaskProgressRepository.MISSED_PREVIOUS_TASK + """
               as missedPreviousTask,
               (select min(proof.decidedAt)
        """ + TaskProgressRepository.OPEN_APPEALS + """
               ) as firstAppealDecisionAt
          from ChallengeParticipantEntity participant
          join participant.challenge challenge
          join challenge.days programDay
          join programDay.tasks task
         where participant.userId = :userId
           and task.id = :taskId
        """)
    Optional<CameraAccess> findTaskAccess(@Param("userId") UUID userId, @Param("taskId") UUID taskId);
}
