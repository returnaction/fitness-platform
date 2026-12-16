package io.github.returnaction.fitness.moderation.review.repository;

import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Хранит команду и факты решения в одной транзакции с закрытием карточки. */
public interface DecisionRepository extends Repository<ModerationReviewCaseEntity, UUID> {

    /** Возвращает сохранённый ответ до проверки доступности дела и зависимостей. */
    @Query(value = """
        select request_fingerprint as fingerprint, cast(response_body as text) as body
          from moderation_idempotency_requests
         where actor_user_id = :actor and operation = 'recordReviewDecision' and key_digest = :digest
        """, nativeQuery = true)
    SavedResponse find(UUID actor, byte[] digest);

    /** Результат с отпечатком команды для проверки равенства. */
    interface SavedResponse {
        byte[] getFingerprint();
        String getBody();
    }

    /** Конкурирующий повтор ждёт commit первой команды на уникальном ключе. */
    @Modifying
    @Query(value = """
        insert into moderation_idempotency_requests
            (id, actor_user_id, operation, key_digest, request_fingerprint, state, created_at, updated_at)
        values (:id, :actor, 'recordReviewDecision', :digest, :fingerprint, 'PENDING', now(), now())
        on conflict (actor_user_id, operation, key_digest) do nothing
        """, nativeQuery = true)
    int reserve(UUID id, UUID actor, byte[] digest, byte[] fingerprint);

    /** Завершает только что зарегистрированную команду и сохраняет квитанцию повтора. */
    @Modifying
    @Query(value = """
        update moderation_idempotency_requests set state = 'COMPLETED', response_status = 201,
               response_body = cast(:receipt as jsonb), updated_at = :time where id = :id
        """, nativeQuery = true)
    void complete(UUID id, String receipt, Instant time);

    /** Копирует привязку из заблокированной карточки. */
    @Modifying
    @Query(value = """
        insert into moderation_review_decisions
            (id, case_id, moderator_user_id, admission_id, admission_version, verdict, reason, observed, created_at)
        select :decision, id, :actor, admission_id, admission_version, :verdict, :reason,
               cast(:observed as jsonb), :time from moderation_review_cases where id = :caseId
        """, nativeQuery = true)
    void recordDecision(UUID decision, UUID caseId, UUID actor, String verdict, String reason, String observed, Instant time);

    /** При неподходящей записи не оставляет данных для обучения. */
    @Modifying
    @Query(value = """
        update moderation_review_cases set state = 'DECIDED', version = version + 1, updated_at = :time,
               candidate_counts = case when :discard then null else candidate_counts end
         where id = :caseId
        """, nativeQuery = true)
    void close(UUID caseId, Instant time, boolean discard);

    /** Фиксирует переход без содержимого решения или ключа повтора. */
    @Modifying
    @Query(value = """
        insert into moderation_audit
            (id, actor_user_id, actor_type, action, object_type, object_id, request_id, details, occurred_at)
        select gen_random_uuid(), :actor, 'MODERATOR', 'CASE_DECIDED', 'REVIEW_CASE', id, :requestId,
               jsonb_build_object('from','OPEN','to',state,'version',version), :time
          from moderation_review_cases where id = :caseId
        """, nativeQuery = true)
    void audit(UUID actor, UUID caseId, UUID requestId, Instant time);

    /** Белый список полей события исключает автора, наблюдение и подсказку. */
    @Modifying
    @Query(value = """
        insert into moderation_outbox (event_id,event_type,schema_version,aggregate_id,payload,created_at)
        select gen_random_uuid(), 'moderation.review_decided', 1, c.submission_id,
               jsonb_strip_nulls(jsonb_build_object(
                   'decisionId',d.id, 'caseId',c.id, 'submissionId',c.submission_id, 'taskId',c.task_id,
                   'admissionId',d.admission_id, 'admissionVersion',d.admission_version, 'verdict',d.verdict,
                   'reason',d.reason, 'decidedAt',to_char(d.created_at at time zone 'UTC','YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
               )), d.created_at
          from moderation_review_decisions d join moderation_review_cases c on c.id = d.case_id
         where d.id = :decision
        """, nativeQuery = true)
    void enqueue(UUID decision);
}
