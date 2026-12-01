package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeTaskEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Сохраняет задания дней вместе с выбранными упражнениями и целями.
 */
public interface ChallengeTaskRepository extends JpaRepository<ChallengeTaskEntity, UUID> {
}
