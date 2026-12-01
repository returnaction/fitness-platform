package io.github.returnaction.fitness.challenge.publication.repository;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Читает и записывает заявки в базе Challenge. Через него публикация находит повторы, а планировщик —
 * заявки, которые пора продолжить.
 */
public interface ChallengeCreationOperationRepository extends JpaRepository<ChallengeCreationOperationEntity, UUID> {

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

    /**
     * Пробует вставить новую заявку с программой и снимками. Возвращает 1 при вставке или 0, если этот
     * автор уже занял ключ.
     */
    @Modifying
    @Query(value = """
        INSERT INTO challenge_creation_operations
          (id, creator_user_id, idempotency_key, request_fingerprint, challenge_id, publication_payload, next_attempt_at)
        VALUES (:id, :author, :key, :fingerprint, :challengeId, CAST(:payload AS jsonb), now())
        ON CONFLICT (creator_user_id, idempotency_key) DO NOTHING
        """, nativeQuery = true)
    int insertPending(UUID id, UUID author, UUID key, byte[] fingerprint, UUID challengeId, String payload);

    /**
     * Проверяет, есть ли у автора заявка с таким ключом, когда ошибка формы мешает обработать повтор
     * обычным путём.
     */
    boolean existsByCreatorUserIdAndIdempotencyKey(UUID creatorUserId, UUID idempotencyKey);

    /**
     * Находит заявку по ID и берёт блокировку записи до конца транзакции, чтобы параллельные обработчики
     * согласованно меняли её состояние.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from ChallengeCreationOperationEntity o where o.id = :id")
    Optional<ChallengeCreationOperationEntity> lockOperation(@Param("id") UUID id);

    /**
     * Выбирает до 100 незавершённых заявок с наступившим временем повтора, начиная с самых ранних. Заявки
     * с причиной ручной сверки пропускает.
     */
    @Query(value = """
        SELECT id FROM challenge_creation_operations
        WHERE next_attempt_at <= now() AND review_reason IS NULL
          AND state IN ('PENDING_RESERVE','RESERVED','RELEASING')
        ORDER BY next_attempt_at, id LIMIT 100
        """, nativeQuery = true)
    List<UUID> dueOperations();

    /**
     * Ищет операцию по её ID и владельцу, чтобы пользователь мог читать только собственные заявки.
     */
    Optional<ChallengeCreationOperationEntity> findByIdAndCreatorUserId(UUID id, UUID creatorUserId);
}
