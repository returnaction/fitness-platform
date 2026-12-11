package io.github.returnaction.fitness.challenge.program.repository;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantEntity;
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
}
