package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.grpc.InvalidCoinsResponseException;
import java.util.Locale;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.challenge.publication.grpc.CoinReservationClient;
import tools.jackson.databind.ObjectMapper;
import java.time.temporal.ChronoUnit;
import java.time.Clock;
import io.grpc.StatusRuntimeException;
import lombok.extern.slf4j.Slf4j;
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

@Slf4j
@Service
@RequiredArgsConstructor
public class ChallengePublicationService {

    private final ChallengeCreationOperationRepository operationRepository;
    private final PublicationRequestFingerprint requestFingerprint;
    private final PublicationPreparationService preparation;
    private final CoinReservationClient coins;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final PublicationTransactionService transactions;

    public boolean hasOperation(UUID author, UUID key) {
        return operationRepository.existsByCreatorUserIdAndIdempotencyKey(author, key);
    }

    public ResponseEntity<?> publish(UUID author, UUID key, CreateChallengeRequest request, String token) {
        return replayOrCreate(author, key, request, () -> {
            var payload = preparation.prepare(request, token);
            var prepared = transactions.prepare(author, key, requestFingerprint.calculate(request), payload);
            var operation = prepared.operation();
            if (prepared.created()) {
                try {
                    // Одному POST доступны резерв, финализация и, при необходимости, возврат.
                    for (int step = 0; step < 3; step++) {
                        var previousState = operation.getState();
                        advance(operation.getId());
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

    public void advance(UUID id) {
        var claimed = transactions.claim(id);
        if (claimed.isEmpty()) {
            return;
        }
        var operation = claimed.get();
        if (!operation.getCreatedAt().plus(5, ChronoUnit.MINUTES).isAfter(clock.instant())) {
            log.warn("Publication pending for five minutes: operation={}", id);
        }
        try {
            switch (operation.getState()) {
                case PENDING_RESERVE -> reserve(operation);
                case RESERVED -> transactions.finalizeReserved(id);
                case RELEASING -> release(operation);
                default -> { }
            }
        } catch (InvalidCoinsResponseException ex) {
            transactions.requireReview(id, operation.getState(), "invalid_coins_response");
        } catch (StatusRuntimeException ex) {
            var status = ex.getStatus();
            String reason = switch (status.getCode()) {
                case UNAVAILABLE, DEADLINE_EXCEEDED, INTERNAL, UNKNOWN, CANCELLED, ABORTED, RESOURCE_EXHAUSTED -> null;
                case FAILED_PRECONDITION -> switch (status.getDescription()) {
                    case "hold_challenge_mismatch", "hold_not_releasable", "stake_set_sealed" -> status.getDescription();
                    case null, default -> "failed_precondition";
                };
                case ALREADY_EXISTS -> "operation_id_conflict";
                case NOT_FOUND -> "hold_not_found";
                default -> status.getCode().name().toLowerCase(Locale.ROOT);
            };
            if (reason != null) {
                transactions.requireReview(id, operation.getState(), reason);
            }
        }
    }

    private void release(ChallengeCreationOperationEntity operation) {
        coins.release(operation.getReleaseOperationId(), operation.getHoldId(),
            operation.getChallengeId(), ReleaseReason.JOIN_NOT_CONFIRMED);
        transactions.confirmRelease(operation.getId());
    }

    private void reserve(ChallengeCreationOperationEntity operation) {
        var id = operation.getId();
        var payload = mapper.readValue(operation.getPublicationPayload(), PublicationPayload.class);
        var result = coins.reserve(id, operation.getCreatorUserId(), operation.getChallengeId(), payload.program().stakeAmount());
        switch (result.getOutcome()) {
            case RESERVED -> transactions.recordReserve(id, UUID.fromString(result.getHoldId()), false);
            case INSUFFICIENT_FUNDS -> transactions.recordReserve(id, null, true);
            case ACTIVE_HOLD_EXISTS -> transactions.requireReview(id, operation.getState(), "active_hold_exists");
            default -> transactions.requireReview(id, operation.getState(), "invalid_coins_response");
        }
    }
}
