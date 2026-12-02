package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeParticipantEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Сохраняет участие автора в той же транзакции, в которой создаётся челлендж.
 */
public interface ChallengeParticipantRepository extends JpaRepository<ChallengeParticipantEntity, UUID> {
    boolean existsByChallengeIdAndUserId(UUID challengeId, UUID userId);
    long countByChallengeId(UUID challengeId);
}
