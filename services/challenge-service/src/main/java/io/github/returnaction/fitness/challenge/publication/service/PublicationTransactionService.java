package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.util.UUID;
import java.time.Instant;
import java.util.Optional;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState;

@Service
@RequiredArgsConstructor
public class PublicationTransactionService {
    private final JdbcClient jdbc;
    private final ChallengeCreationOperationRepository operations;

    public record Prepared(ChallengeCreationOperationEntity operation, boolean created) {}

    @Transactional
    public Optional<ChallengeCreationOperationEntity> claim(UUID id) {
        var operation = operations.lockOperation(id).orElseThrow();
        var now = Instant.now();
        if (!operation.availableAt(now)) {
            return Optional.empty();
        }
        operation.beginAttempt(now);
        return Optional.of(operation);
    }

    @Transactional
    public void recordReserve(UUID id, UUID hold, boolean insufficientFunds) {
        var operation = operations.lockOperation(id).orElseThrow();
        if (operation.getState() != ChallengeCreationOperationState.PENDING_RESERVE || operation.getReviewReason() != null) {
            return;
        }
        if (insufficientFunds) {
            operation.failed("insufficient_coins", Instant.now());
        } else {
            operation.reserved(hold, Instant.now());
        }
    }

    @Transactional
    public Prepared prepare(UUID creator, UUID key, byte[] fingerprint, String payload) {
        int inserted = jdbc.sql("""
            INSERT INTO challenge_creation_operations
              (id, creator_user_id, idempotency_key, request_fingerprint, challenge_id, publication_payload, next_attempt_at)
            VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), now())
            ON CONFLICT (creator_user_id, idempotency_key) DO NOTHING
            """).params(UUID.randomUUID(), creator, key, fingerprint, UUID.randomUUID(), payload).update();
        var operation = operations.findByCreatorAndKey(creator, key).orElseThrow();
        if (!MessageDigest.isEqual(operation.getRequestFingerprint(), fingerprint)) {
            throw new IdempotencyKeyConflictException();
        }
        return new Prepared(operation, inserted == 1);
    }
}
