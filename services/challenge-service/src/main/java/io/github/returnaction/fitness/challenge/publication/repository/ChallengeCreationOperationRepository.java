package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ChallengeCreationOperationRepository extends JpaRepository<ChallengeCreationOperationEntity, UUID> {

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from ChallengeCreationOperationEntity o where o.id = :id")
    Optional<ChallengeCreationOperationEntity> lockOperation(@Param("id") UUID id);

    /**
     * Ищет предыдущую попытку публикации этого автора с тем же ключом.
     */
    @Query(value = """
        SELECT *
        FROM challenge_creation_operations
        WHERE creator_user_id = :creatorUserId
          AND idempotency_key = :idempotencyKey
        """, nativeQuery = true)
    Optional<ChallengeCreationOperationEntity> findByCreatorAndKey(@Param("creatorUserId") UUID creatorUserId,
                                                                   @Param("idempotencyKey") UUID idempotencyKey);
}
