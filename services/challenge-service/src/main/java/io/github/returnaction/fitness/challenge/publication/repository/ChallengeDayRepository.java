package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeDayEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ChallengeDayRepository extends JpaRepository<ChallengeDayEntity, UUID> {
}
