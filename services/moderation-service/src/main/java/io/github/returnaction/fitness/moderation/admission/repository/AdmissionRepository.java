package io.github.returnaction.fitness.moderation.admission.repository;

import io.github.returnaction.fitness.moderation.admission.repository.projection.AdmissionGuard;
import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Сохраняет входящие события Challenge, состояние допуска и открытие карточки. */
public interface AdmissionRepository extends Repository<ModerationReviewCaseEntity, UUID> {

    /** Отличает новое событие от повтора и перепривязки уже обработанного ID. */
    @Query(value = """
        SELECT payload_digest = :digest FROM moderation_inbox
         WHERE consumer = :consumer AND event_id = :eventId
        """, nativeQuery = true)
    Optional<Boolean> matches(String consumer, UUID eventId, byte[] digest);

    /** При совпадении ключа оставляет отпечаток первого сообщения. */
    @Modifying
    @Query(value = """
        INSERT INTO moderation_inbox (consumer, event_id, payload_digest, processed_at)
        VALUES (:consumer, :eventId, :digest, :now)
        ON CONFLICT DO NOTHING
        """, nativeQuery = true)
    int record(String consumer, UUID eventId, byte[] digest, Instant now);

    /** Создаёт строку для сериализации по submission_id. Возможны конфликты обоих ключей. */
    @Modifying
    @Query(value = """
        INSERT INTO moderation_admission_guards
            (submission_id, admission_id, highest_version, state, payload_digest, updated_at)
        VALUES (:submissionId, :admissionId, :version, :state, :digest, :now)
        ON CONFLICT DO NOTHING
        """, nativeQuery = true)
    void initialize(UUID submissionId, UUID admissionId, long version, String state, byte[] digest, Instant now);

    /** Отсутствие строки после INSERT означает, что admission_id занят другой отправкой. */
    @Query(value = """
        SELECT admission_id AS "admissionId", highest_version AS "highestVersion",
               payload_digest = :digest AS "samePayload", analysis_timeouts AS "analysisTimeouts"
          FROM moderation_admission_guards
         WHERE submission_id = :submissionId FOR UPDATE
        """, nativeQuery = true)
    Optional<AdmissionGuard> lock(UUID submissionId, byte[] digest);

    /** Переходит на следующую версию после блокировки и проверки стабильного идентификатора. */
    @Modifying
    @Query(value = """
        UPDATE moderation_admission_guards
           SET highest_version = :version, state = :state, payload_digest = :digest,
               analysis_timeouts = 0, updated_at = :now
         WHERE submission_id = :submissionId
        """, nativeQuery = true)
    void advance(UUID submissionId, long version, String state, byte[] digest, Instant now);

    /** Учитывает таймаут только при удержании блокировки проверенной версии. */
    @Modifying
    @Query(value = """
        UPDATE moderation_admission_guards
           SET analysis_timeouts = analysis_timeouts + 1, updated_at = :now
         WHERE submission_id = :submissionId
        """, nativeQuery = true)
    void incrementTimeouts(UUID submissionId, Instant now);

    /** При новой версии отменяет открытую карточку с аудитом. Решение не перезаписывает. */
    @Modifying
    @Query(value = """
        WITH cancelled AS (
            UPDATE moderation_review_cases
               SET state = 'CANCELLED', version = version + 1, updated_at = :now
             WHERE submission_id = :submissionId AND state = 'OPEN'
            RETURNING id, version
        )
        INSERT INTO moderation_audit
            (id, actor_type, action, object_type, object_id, request_id, details, occurred_at)
        SELECT gen_random_uuid(), 'SYSTEM', 'CASE_CANCELLED', 'REVIEW_CASE', id, :eventId,
               jsonb_build_object('state', 'CANCELLED', 'version', version), :now
          FROM cancelled
        """, nativeQuery = true)
    void cancel(UUID submissionId, UUID eventId, Instant now);

    /** Не позволяет повторно анализировать ту же версию под новым ID события даже после решения. */
    @Query(value = """
        SELECT EXISTS (SELECT 1 FROM moderation_review_cases
                       WHERE submission_id = :submissionId AND admission_version = :version)
        """, nativeQuery = true)
    boolean hasCase(UUID submissionId, long version);

    /** При смене допуска удаляет варианты даже у уже закрытой карточки. */
    @Modifying
    @Query(value = """
        UPDATE moderation_review_cases SET candidate_counts = NULL
         WHERE submission_id = :submissionId AND candidate_counts IS NOT NULL
        """, nativeQuery = true)
    void discardCandidates(UUID submissionId);

    /** Пустой массив исключает из обучения все ранее разрешённые записи. */
    @Modifying
    @Query(value = """
        UPDATE moderation_review_cases SET candidate_counts = NULL
         WHERE candidate_counts IS NOT NULL AND submission_id <> ALL (:allowed)
        """, nativeQuery = true)
    void discardUnapprovedCandidates(UUID[] allowed);

    /** Записывает подсказку и разрешённые варианты вместе со снимком задания. */
    @Modifying
    @Query(value = """
        INSERT INTO moderation_review_cases
            (id, submission_id, task_id, admission_id, admission_version, asset_id, asset_generation,
             task_snapshot, state, version, created_at, updated_at, ai_status, ai_count, counter_version, candidate_counts)
        VALUES (:id, :submissionId, :taskId, :admissionId, :version, :assetId, 1,
                CAST(:snapshot AS jsonb), 'OPEN', 1, :now, :now, :status, :count, :counterVersion, :candidates)
        """, nativeQuery = true)
    void open(UUID id, UUID submissionId, UUID taskId, UUID admissionId, long version, UUID assetId,
              String snapshot, Instant now, String status, Integer count, String counterVersion, Integer[] candidates);

    /** Записывает системное действие, его причину связывает с исходным событием Challenge. */
    @Modifying
    @Query(value = """
        INSERT INTO moderation_audit
            (id, actor_type, action, object_type, object_id, request_id, details, occurred_at)
        VALUES (gen_random_uuid(), 'SYSTEM', :action, :objectType, :objectId, :eventId,
                jsonb_build_object('version', :version), :now)
        """, nativeQuery = true)
    void audit(String action, String objectType, UUID objectId, UUID eventId, long version, Instant now);
}
