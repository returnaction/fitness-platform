package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Сохраняет сам челлендж после того, как Coins подтвердил резерв ставки автора.
 */
public interface ChallengeRepository extends JpaRepository<ChallengeEntity, UUID> {
}
