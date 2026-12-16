package io.github.returnaction.fitness.challenge.review.repository;

import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Сериализует получение одного события и сохраняет отпечаток без данных записи. */
public interface VideoInboxRepository extends Repository<ChallengeProofAuthorizationEntity, UUID> {

    /** Конкурентный повтор ждёт исхода первой транзакции и не меняет исходный отпечаток. */
    @Modifying
    @Query(value = """
        INSERT INTO challenge_inbox (consumer, event_id, payload_digest, processed_at)
        VALUES (:consumer, :eventId, :digest, :now)
        ON CONFLICT DO NOTHING
        """, nativeQuery = true)
    int record(String consumer, UUID eventId, byte[] digest, Instant now);

    /** После конфликта вставки видит зафиксированный отпечаток первого сообщения. */
    @Query(value = """
        SELECT payload_digest = :digest FROM challenge_inbox WHERE consumer = :consumer AND event_id = :eventId
        """, nativeQuery = true)
    boolean matches(String consumer, UUID eventId, byte[] digest);
}
