package io.github.returnaction.fitness.challenge.program.repository;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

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
}
