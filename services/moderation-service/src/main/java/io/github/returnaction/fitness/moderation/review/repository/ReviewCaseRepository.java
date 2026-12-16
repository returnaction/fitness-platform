package io.github.returnaction.fitness.moderation.review.repository;

import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Читает очередь в порядке создания. Блокирует карточку только при записи решения. */
public interface ReviewCaseRepository extends Repository<ModerationReviewCaseEntity, UUID> {
    Optional<ModerationReviewCaseEntity> findById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ModerationReviewCaseEntity c where c.id = :id")
    Optional<ModerationReviewCaseEntity> lock(UUID id);

    boolean existsByIdAndState(UUID id, String state);

    /** Выбирает только данные списка и одну дополнительную строку для продолжения. */
    @Query(value = """
        select id, version, ai_status as "aiStatus", created_at as "createdAt",
               task_snapshot ->> 'exerciseName' as "exerciseName",
               task_snapshot ->> 'variationName' as "variationName",
               cast(task_snapshot -> 'target' as text) as target
          from moderation_review_cases
         where state = 'OPEN'
           and (created_at,id) > (coalesce(cast(:afterTime as timestamptz), '-infinity'), :afterId)
         order by created_at,id limit :size
        """, nativeQuery = true)
    List<QueueRow> page(Instant afterTime, UUID afterId, int size);

    /** Проекция одной строки списка. */
    interface QueueRow {
        UUID getId();
        long getVersion();
        String getAiStatus();
        Instant getCreatedAt();
        String getExerciseName();
        String getVariationName();
        String getTarget();
    }
}
