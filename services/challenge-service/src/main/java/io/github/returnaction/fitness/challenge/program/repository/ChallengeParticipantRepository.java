package io.github.returnaction.fitness.challenge.program.repository;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantEntity;
import io.github.returnaction.fitness.challenge.refund.dto.RefundForProcessing;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Сохраняет подтверждённое участие и читает состав челленджа.
 */
public interface ChallengeParticipantRepository extends JpaRepository<ChallengeParticipantEntity, UUID> {
    /**
     * Читает подтверждённый состав в порядке вступления.
     */
    @Query("select p.userId from ChallengeParticipantEntity p where p.challenge.id = :id order by p.joinSequence")
    List<UUID> findMemberIds(UUID id);

    boolean existsByChallengeIdAndUserId(UUID challengeId, UUID userId);

    long countByChallengeId(UUID challengeId);

    /**
     * Считает подтверждённые места при проверке условия старта.
     */
    @Query("select count(p) from ChallengeParticipantEntity p where p.challenge.id = :id and p.status = JOINED")
    long countJoinedParticipants(UUID id);

    /**
     * Переводит в ACTIVE только подтверждённые места заблокированного турнира.
     */
    @Modifying
    @Query("""
        update ChallengeParticipantEntity p set p.status = ACTIVE, p.updatedAt = :now, p.version = p.version + 1
        where p.challenge.id = :id and p.status = JOINED
        """)
    void markJoinedParticipantsActive(UUID id, Instant now);

    /** Назначает каждому участнику свой возврат, сохраняя уже выданные UUID. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
        update challenge_participants
        set refund_status = 'PENDING', refund_operation_id = gen_random_uuid(),
            refund_next_attempt_at = :now, updated_at = :now, version = version + 1
        where challenge_id = :challengeId and status = 'JOINED' and refund_status is null
        """, nativeQuery = true)
    void scheduleParticipantRefunds(UUID challengeId, Instant now);

    /**
     * Берёт в работу несколько возвратов ставок, для которых уже наступило время обработки.
     * Если другой сервер уже взял возврат, пропускает его и берёт следующий доступный.
     */
    @Query(value = """
        with due as (
            select id, refund_next_attempt_at
            from challenge_participants
            where refund_status = 'PENDING' and refund_next_attempt_at <= :now
            order by refund_next_attempt_at, id
            limit :batchSize for update skip locked
        ), claimed as (
            update challenge_participants as p
            set refund_next_attempt_at = :nextAttemptAt,
                version = p.version + 1, updated_at = :now
            from due
            where p.id = due.id
            returning p.id, p.user_id, p.challenge_id, p.refund_operation_id, p.version,
                      due.refund_next_attempt_at as previous_attempt_at
        )
        select id, user_id, challenge_id, refund_operation_id, version from claimed
        order by previous_attempt_at, id
        """, nativeQuery = true)
    List<RefundForProcessing> takeRefundsForProcessing(int batchSize, Instant now, Instant nextAttemptAt);
}
