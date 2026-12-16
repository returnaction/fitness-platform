package io.github.returnaction.fitness.challenge.progress.repository;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantEntity;
import io.github.returnaction.fitness.challenge.progress.repository.projection.UploadProgress;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Управляет заданиями под блокировкой участия в этом же турнире. */
public interface TaskProgressRepository extends Repository<ChallengeParticipantEntity, UUID> {

    /** Для выдачи и камеры. К открытию нового дня каждое предыдущее задание требует разрешения 029. */
    String MISSED_PREVIOUS_TASK = """
        exists (
            select 1 from ChallengeTaskEntity earlier
            left join ChallengeProofAuthorizationEntity authorization
              on authorization.taskId = earlier.id and authorization.participantId = participant.id
            where earlier.day.challenge = challenge and earlier.day.deadlineAt <= programDay.opensAt
              and authorization.id is null
        )
        """;

    /** В выдаче и проверке камеры учитываем только ещё не закрытые апелляции этого участия. */
    String OPEN_APPEALS = """
        from ParticipantTaskStateEntity pending
        join ChallengeProofAuthorizationEntity proof
          on proof.participantId = pending.participantId and proof.taskId = pending.taskId
        where pending.participantId = participant.id and pending.status = 'AWAITING_APPEAL'
        """;

    /** Нативные запросы выдачи разрешения и допуска используют одну и ту же пару s. */
    String FIRST_APPEAL = """
        (SELECT min(proof.decided_at) FROM participant_task_states pending
           JOIN challenge_proof_authorizations proof
             ON proof.participant_id = pending.participant_id AND proof.task_id = pending.task_id
          WHERE pending.participant_id = s.participant_id AND pending.status = 'AWAITING_APPEAL')
        AS "firstAppealDecisionAt"
        """;

    /** Создаёт пары разом для всей программы, сохраняя прогресс при повторе. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
        INSERT INTO participant_task_states (participant_id, task_id)
        SELECT p.id, t.id
        FROM challenge_participants p
        JOIN challenge_days d ON d.challenge_id = p.challenge_id
        JOIN challenge_tasks t ON t.challenge_day_id = d.id
        WHERE p.challenge_id = :challengeId
        ON CONFLICT (participant_id, task_id) DO NOTHING
        """, nativeQuery = true)
    void initialize(UUID challengeId);

    /** Блокирует задание и отдельно сообщает о пропуске предыдущего дня до прохода планировщика. */
    @Query(value = """
        SELECT s.status, EXISTS (
            SELECT 1 FROM participant_task_states earlier
            JOIN challenge_tasks et ON et.id = earlier.task_id
            JOIN challenge_days ed ON ed.id = et.challenge_day_id
            WHERE earlier.participant_id = s.participant_id AND earlier.status = 'NOT_STARTED'
              AND ed.deadline_at <= d.opens_at
        ) AS "missedPreviousTask",
        """ + FIRST_APPEAL + """
        FROM participant_task_states s
        JOIN challenge_tasks t ON t.id = s.task_id
        JOIN challenge_days d ON d.id = t.challenge_day_id
        WHERE s.participant_id = :participantId AND s.task_id = :taskId
        FOR UPDATE OF s
        """, nativeQuery = true)
    UploadProgress lockForUpload(UUID participantId, UUID taskId);

    /** Фиксирует начало передачи в уже заблокированной строке задания. */
    @Modifying
    @Query(value = """
        UPDATE participant_task_states SET status = 'UNDER_REVIEW'
        WHERE participant_id = :participantId AND task_id = :taskId
        """, nativeQuery = true)
    void startUpload(UUID participantId, UUID taskId);

    /** Завершает только начатую передачу при подтверждённом опоздании. */
    @Modifying
    @Query(value = """
        UPDATE participant_task_states SET status = 'FAILED'
        WHERE participant_id = :participantId AND task_id = :taskId AND status = 'UNDER_REVIEW'
        """, nativeQuery = true)
    int failUpload(UUID participantId, UUID taskId);

    /** Применяет вердикт к заданию, чей допуск уже сверен под блокировкой участия. */
    @Modifying
    @Query(value = """
        UPDATE participant_task_states SET status = :status
         WHERE participant_id = :participantId AND task_id = :taskId
        """, nativeQuery = true)
    void setReviewResult(UUID participantId, UUID taskId, String status);

    /** Повторное нарушение техники не сбрасывает статус участника или сроки других заданий. */
    @Modifying
    @Query(value = """
        UPDATE challenge_participants
           SET status = 'AWAITING_DECISION', updated_at = :now, version = version + 1
         WHERE id = :participantId AND status = 'ACTIVE'
        """, nativeQuery = true)
    void awaitDecision(UUID participantId, Instant now);

    /** Проверяет также предыдущие дни выбывшего игрока, чтобы уточнить первый день провала. */
    @Query(value = """
        SELECT p.id FROM challenge_participants p
         WHERE EXISTS (
               SELECT 1 FROM participant_task_states s
               JOIN challenge_proof_authorizations a
                 ON a.participant_id = s.participant_id AND a.task_id = s.task_id
              WHERE s.participant_id = p.id AND s.status = 'AWAITING_APPEAL' AND a.decided_at <= :cutoff)
         ORDER BY p.id LIMIT :batchSize FOR UPDATE OF p SKIP LOCKED
        """, nativeQuery = true)
    List<UUID> lockExpiredAppeals(Instant cutoff, int batchSize);

    /** До реализации подачи апелляций все открытые права завершаются через сутки от решения. */
    @Modifying
    @Query(value = """
        UPDATE participant_task_states s SET status = 'FAILED'
          FROM challenge_proof_authorizations a
         WHERE a.participant_id = s.participant_id AND a.task_id = s.task_id
           AND s.participant_id IN (:participants) AND s.status = 'AWAITING_APPEAL'
           AND a.decided_at <= :cutoff
        """, nativeQuery = true)
    void expireAppeals(List<UUID> participants, Instant cutoff);

    /** Окончательный провал прекращает все права на апелляцию только в том же дне. */
    @Modifying
    @Query(value = """
        UPDATE participant_task_states s SET status = 'FAILED'
          FROM challenge_tasks t
         WHERE t.id = s.task_id AND s.participant_id IN (:participants) AND s.status = 'AWAITING_APPEAL'
           AND EXISTS (
               SELECT 1 FROM participant_task_states other
               JOIN challenge_tasks ot ON ot.id = other.task_id
              WHERE other.participant_id = s.participant_id AND other.status = 'FAILED'
                AND ot.challenge_day_id = t.challenge_day_id)
        """, nativeQuery = true)
    void cancelAppealsOnFailedDays(List<UUID> participants);

    /** Пропускает занятых выдачей разрешения участников до следующего прохода. */
    @Query(value = """
        SELECT p.id
        FROM challenge_participants p
        JOIN challenges c ON c.id = p.challenge_id
        WHERE c.status IN ('ACTIVE', 'AWAITING_RESULTS')
          AND p.status IN ('ACTIVE', 'AWAITING_DECISION')
          AND EXISTS (
              SELECT 1 FROM participant_task_states s
              JOIN challenge_tasks t ON t.id = s.task_id
              JOIN challenge_days d ON d.id = t.challenge_day_id
              WHERE s.participant_id = p.id AND s.status = 'NOT_STARTED' AND d.deadline_at <= :now
          )
        ORDER BY p.id
        LIMIT :batchSize FOR UPDATE OF p SKIP LOCKED
        """, nativeQuery = true)
    List<UUID> lockOverdueParticipants(Instant now, int batchSize);

    /** Проверяет состояние повторно после захвата участников и блокирует строки пропущенных заданий. */
    @Modifying
    @Query(value = """
        UPDATE participant_task_states s SET status = 'FAILED'
        FROM challenge_tasks t JOIN challenge_days d ON d.id = t.challenge_day_id
        WHERE s.task_id = t.id AND s.participant_id IN (:participants)
          AND s.status = 'NOT_STARTED' AND d.deadline_at <= :now
        """, nativeQuery = true)
    void failMissedTasks(List<UUID> participants, Instant now);

    /** Возвращает изменённые участия. При позднем событии учитывает самый ранний день провала. */
    @Query(value = """
        WITH first_failure AS (
            SELECT DISTINCT ON (s.participant_id) s.participant_id, d.id AS day_id
            FROM participant_task_states s
            JOIN challenge_tasks t ON t.id = s.task_id
            JOIN challenge_days d ON d.id = t.challenge_day_id
            WHERE s.participant_id IN (:participants) AND s.status = 'FAILED'
            ORDER BY s.participant_id, d.day_number
        ), eliminated AS (
            UPDATE challenge_participants p
            SET status = 'ELIMINATED', eliminated_day_id = f.day_id, updated_at = :now, version = version + 1
            FROM first_failure f
            WHERE p.id = f.participant_id AND p.eliminated_day_id IS DISTINCT FROM f.day_id
            RETURNING p.id
        )
        SELECT id FROM eliminated
        """, nativeQuery = true)
    List<UUID> eliminate(List<UUID> participants, Instant now);
}
