package io.github.returnaction.fitness.challenge.proof.repository;

import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.repository.projection.ProofTaskContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Сериализует выдачи одного участника и сохраняет разрешения Challenge. */
public interface ChallengeProofAuthorizationRepository extends Repository<ChallengeProofAuthorizationEntity, UUID> {

    /** Сохраняет доступ к повтору даже после окончания турнира или выбытия игрока. */
    @Query(value = """
        SELECT c.id AS "challengeId", c.status AS "challengeStatus",
               p.id AS "participantId", p.status AS "participantStatus",
               d.day_number AS "dayNumber", d.opens_at AS "opensAt", d.deadline_at AS "deadlineAt",
               t.id AS "taskId", CAST(t.exercise_snapshot AS text) AS "exerciseSnapshot",
               CAST(t.target_snapshot AS text) AS "targetSnapshot"
          FROM challenge_tasks t
          JOIN challenge_days d ON d.id = t.challenge_day_id
          JOIN challenges c ON c.id = d.challenge_id
          JOIN challenge_participants p ON p.challenge_id = c.id AND p.user_id = :userId
         WHERE t.id = :taskId
           FOR SHARE OF c, d
           FOR UPDATE OF p
        """, nativeQuery = true)
    Optional<ProofTaskContext> lockTask(@Param("userId") UUID userId, @Param("taskId") UUID taskId);

    /** Отдельный запрос видит все совпадения, зафиксированные за время ожидания блокировки. */
    @Query("""
        select a from ChallengeProofAuthorizationEntity a
         where a.operationId = :operationId
            or a.submissionId = :submissionId
            or (a.participantId = :participantId and a.taskId = :taskId)
        """)
    List<ChallengeProofAuthorizationEntity> findMatches(@Param("operationId") UUID operationId,
                                                        @Param("submissionId") UUID submissionId,
                                                        @Param("participantId") UUID participantId,
                                                        @Param("taskId") UUID taskId);

    ChallengeProofAuthorizationEntity save(ChallengeProofAuthorizationEntity authorization);
}
