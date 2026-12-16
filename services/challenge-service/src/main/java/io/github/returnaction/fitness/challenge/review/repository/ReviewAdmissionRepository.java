package io.github.returnaction.fitness.challenge.review.repository;

import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import io.github.returnaction.fitness.challenge.review.repository.projection.ReviewCandidate;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает условия допуска и сохраняет его версию вместе с событием для Moderation. */
public interface ReviewAdmissionRepository extends Repository<ChallengeProofAuthorizationEntity, UUID> {

    String CANDIDATES = """
        SELECT a.id, a.task_id AS "taskId", a.submission_id AS "submissionId", a.asset_id AS "assetId",
               a.admission_id AS "admissionId", a.admission_version AS "admissionVersion",
               a.admission_state AS "admissionState", p.status AS "participantStatus",
               c.status AS "challengeStatus", s.status AS "taskStatus",
               CAST(t.exercise_snapshot AS text) AS "exerciseSnapshot",
               CAST(t.target_snapshot AS text) AS "targetSnapshot",
               (SELECT min(rd.deadline_at) FROM participant_task_states remaining
                  JOIN challenge_tasks rt ON rt.id = remaining.task_id
                  JOIN challenge_days rd ON rd.id = rt.challenge_day_id
                 WHERE remaining.participant_id = p.id AND remaining.status = 'NOT_STARTED'
               ) AS "firstUnstartedDeadline",
               EXISTS (SELECT 1 FROM participant_task_states other
                         JOIN challenge_tasks ot ON ot.id = other.task_id
                         JOIN challenge_days od ON od.id = ot.challenge_day_id
                        WHERE other.participant_id = p.id AND other.status = 'AWAITING_APPEAL'
                          AND od.day_number < d.day_number) AS "earlierAppeal",
        """ + TaskProgressRepository.FIRST_APPEAL + """
          FROM challenge_proof_authorizations a
          JOIN challenge_participants p ON p.id = a.participant_id
          JOIN participant_task_states s ON s.participant_id = p.id AND s.task_id = a.task_id
          JOIN challenge_tasks t ON t.id = a.task_id
          JOIN challenge_days d ON d.id = t.challenge_day_id AND d.challenge_id = p.challenge_id
          JOIN challenges c ON c.id = p.challenge_id
        """;

    /** Участник сериализует изменения всех своих заданий, в том числе выбытие по другому заданию. */
    @Query(value = """
        SELECT p.id FROM challenge_proof_authorizations a
          JOIN challenge_participants p ON p.id = a.participant_id
         WHERE a.id = :authorizationId FOR UPDATE OF p
        """, nativeQuery = true)
    Optional<UUID> lockParticipant(UUID authorizationId);

    /** Сериализует решения и дедлайны одного игрока до чтения текущей версии допуска. */
    @Query(value = """
        SELECT p.id FROM challenge_proof_authorizations a
          JOIN challenge_participants p ON p.id = a.participant_id
         WHERE a.admission_id = :admissionId FOR UPDATE OF p
        """, nativeQuery = true)
    Optional<UUID> lockParticipantByAdmission(UUID admissionId);

    /** Привязывает вердикт к допуску под блокировкой участника. Чужой decisionId требует разбора. */
    @Modifying
    @Query(value = """
        UPDATE challenge_proof_authorizations SET decision_id = :decisionId, verdict = :verdict,
               reason = :reason, decided_at = :decidedAt
         WHERE id = :id AND NOT EXISTS (
               SELECT 1 FROM challenge_proof_authorizations WHERE decision_id = :decisionId)
        """, nativeQuery = true)
    int recordDecision(UUID id, UUID decisionId, String verdict, String reason, Instant decidedAt);

    /** Читает актуальную пару и разрешение отдельным запросом после ожидания участника. */
    @Query(value = CANDIDATES + " WHERE a.id = :authorizationId FOR UPDATE OF s, a", nativeQuery = true)
    ReviewCandidate lockCandidate(UUID authorizationId);

    /** Пересматривает только незавершённые допуски под блокировкой участника вызывающей операции. */
    @Query(value = CANDIDATES + """
         WHERE p.id = :participantId AND a.admission_state IN ('ADMITTED', 'WAITING')
           AND a.decision_id IS NULL ORDER BY a.id FOR UPDATE OF s, a
        """, nativeQuery = true)
    List<ReviewCandidate> pending(UUID participantId);

    /** У выбывших игроков отзываем все открытые допуски и публикуем только изменившиеся версии. */
    @Modifying
    @Query(value = """
        WITH revoked AS (
            UPDATE challenge_proof_authorizations
               SET admission_state = 'REVOKED', admission_version = admission_version + 1
             WHERE participant_id IN (:participants) AND decision_id IS NULL
               AND admission_state IN ('ADMITTED', 'WAITING')
            RETURNING submission_id, task_id, admission_id, admission_version
        )
        INSERT INTO challenge_outbox (event_id, event_type, schema_version, aggregate_id, payload, created_at)
        SELECT gen_random_uuid(), 'proof.review_admission_revoked', 1, submission_id,
               jsonb_build_object('submissionId', submission_id, 'taskId', task_id,
                                  'admissionId', admission_id, 'admissionVersion', admission_version,
                                  'revokedAt', CAST(:now AS timestamptz), 'reasonCode', 'PARTICIPATION_ENDED'),
               :now
        FROM revoked
        """, nativeQuery = true)
    void revokeForEliminated(List<UUID> participants, Instant now);

    /** Возвращает текущую версию и все привязки одним снимком для проверки по gRPC. */
    @Query(value = CANDIDATES + " WHERE a.admission_id = :admissionId", nativeQuery = true)
    Optional<ReviewCandidate> findAdmission(UUID admissionId);

    /** Первое событие привязывает файл к разрешению, следующие переходы сохраняют его и ID допуска. */
    @Modifying
    @Query(value = """
        UPDATE challenge_proof_authorizations
           SET asset_id = :assetId, admission_id = :admissionId,
               admission_state = :state, admission_version = :version
         WHERE id = :id
        """, nativeQuery = true)
    void saveAdmission(UUID id, UUID assetId, UUID admissionId, String state, long version);

    /** Записывает данные версии 1 без клиентских сведений и адресов хранилища. */
    @Modifying
    @Query(value = """
        INSERT INTO challenge_outbox (event_id, event_type, schema_version, aggregate_id, payload, created_at)
        VALUES (gen_random_uuid(), :type, 1, :submissionId, CAST(:payload AS jsonb), :now)
        """, nativeQuery = true)
    void enqueue(String type, UUID submissionId, String payload, Instant now);
}
