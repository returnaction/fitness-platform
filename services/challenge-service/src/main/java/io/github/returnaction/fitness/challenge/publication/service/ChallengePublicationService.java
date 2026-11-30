package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PendingChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.exception.InsufficientCoinsException;
import io.github.returnaction.fitness.challenge.publication.exception.ScheduledStartPassedException;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class ChallengePublicationService {

    private final ChallengeCreationOperationRepository operationRepository;
    private final PublicationRequestFingerprint requestFingerprint;

    public ResponseEntity<?> replayOrCreate(UUID creatorUserId, UUID idempotencyKey, CreateChallengeRequest request,
                                            Supplier<ResponseEntity<?>> newPublication) {
        return findPreviousResponse(creatorUserId, idempotencyKey, request).orElseGet(newPublication);
    }

    private Optional<ResponseEntity<?>> findPreviousResponse(UUID creatorUserId,
                                                            UUID idempotencyKey,
                                                            CreateChallengeRequest request) {

        var previous = operationRepository.findByCreatorAndKey(creatorUserId, idempotencyKey);
        if (previous.isEmpty()) {
            return Optional.empty();
        }

        var operation = previous.get();
        byte[] savedFingerprint = operation.getRequestFingerprint();
        byte[] currentFingerprint = requestFingerprint.calculate(request);

        if (!MessageDigest.isEqual(savedFingerprint, currentFingerprint)) {
            throw new IdempotencyKeyConflictException();
        }

        return Optional.of(responseForPreviousOperation(operation));
    }

    public ResponseEntity<?> responseForPreviousOperation(ChallengeCreationOperationEntity operation) {
        return switch (operation.getState()) {
            case PENDING_RESERVE, RESERVED, RELEASING -> ResponseEntity.accepted()
                .body(PendingChallengeResponse.from(operation.getId()));

            case SUCCEEDED -> ResponseEntity.status(HttpStatus.CREATED)
                .body(CreateChallengeResponse.from(operation.getChallengeId()));

            case FAILED -> {
                throw switch (operation.getFailureCode()) {
                    case "insufficient_coins" -> new InsufficientCoinsException();
                    case "scheduled_start_passed" -> new ScheduledStartPassedException();
                    default -> new IllegalStateException("Unknown publication failure code");
                };
            }
        };
    }
}
