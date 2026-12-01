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
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiErrorResponse;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class ChallengePublicationService {

    private final ChallengeCreationOperationRepository operationRepository;
    private final PublicationRequestFingerprint requestFingerprint;
    private final PublicationPreparationService preparation;
    private final PublicationProcessor processor;
    private final io.github.returnaction.fitness.challenge.publication.validation.PublicationRequestReader reader;

    public ResponseEntity<?> publish(UUID author, UUID key, tools.jackson.databind.JsonNode body, String token) {
        CreateChallengeRequest request;
        try {
            request = reader.read(body);
        } catch (io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException ex) {
            if (operationRepository.findByCreatorAndKey(author, key).isPresent()) {
                throw new IdempotencyKeyConflictException();
            }
            throw ex;
        }
        return replayOrCreate(author, key, request, () -> {
            var prepared = preparation.prepare(author, key, request, token);
            var operation = prepared.operation();
            if (prepared.created()) {
                try {
                    // Одному POST доступны резерв, финализация и, при необходимости, возврат.
                    for (int step = 0; step < 3; step++) {
                        var previousState = operation.getState();
                        processor.advance(operation.getId());
                        operation = operationRepository.findById(operation.getId()).orElseThrow();
                        if (previousState == operation.getState() || operation.getNextAttemptAt() == null) {
                            break;
                        }
                    }
                } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException ex) {
                    return ResponseEntity.accepted().body(PendingChallengeResponse.from(operation.getId()));
                }
            }
            return responseForPreviousOperation(operation);
        });
    }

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

    public OperationResponse status(UUID author, UUID id, String requestId) {
        var operation = operationRepository.findByIdAndCreatorUserId(id, author)
            .orElseThrow(io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException::new);
        return switch (operation.getState()) {
            case PENDING_RESERVE, RESERVED, RELEASING -> new OperationResponse(id, "PENDING", null, null);
            case SUCCEEDED -> new OperationResponse(id, "SUCCEEDED", CreateChallengeResponse.from(operation.getChallengeId()), null);
            case FAILED -> {
                String message = switch (operation.getFailureCode()) {
                    case "insufficient_coins" -> "Недостаточно монет для ставки.";
                    case "scheduled_start_passed" -> "Время старта уже наступило. Ставка возвращена. Выберите новое время старта.";
                    default -> throw new IllegalStateException("Unknown publication failure code");
                };
                yield new OperationResponse(id, "FAILED", null, new ApiErrorResponse.Error(operation.getFailureCode(),
                    message, java.util.List.of(), requestId));
            }
        };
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
