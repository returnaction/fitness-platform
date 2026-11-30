package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeParticipantEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ChallengeParticipantRepository extends JpaRepository<ChallengeParticipantEntity, UUID> {
}
