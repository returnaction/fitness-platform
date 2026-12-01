package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.grpc.CoinReservationClient;
import io.grpc.StatusRuntimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.extern.slf4j.Slf4j;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class PublicationProcessor {
    private final PublicationTransactionService transactions;
    private final CoinReservationClient coins;
    private final ObjectMapper mapper;

    public void advance(UUID id) {
        var claimed = transactions.claim(id);
        if (claimed.isEmpty()) {
            return;
        }
        var operation = claimed.get();
        if (!operation.getCreatedAt().plus(5, ChronoUnit.MINUTES).isAfter(Instant.now())) {
            log.warn("Publication pending for five minutes: operation={}", id);
        }
        try {
            switch (operation.getState()) {
                case PENDING_RESERVE -> reserve(operation);
                case RESERVED -> transactions.finalizeReserved(id);
                case RELEASING -> release(operation);
                default -> { }
            }
        } catch (io.github.returnaction.fitness.challenge.publication.grpc.InvalidCoinsResponseException ex) {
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
                default -> status.getCode().name().toLowerCase(java.util.Locale.ROOT);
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
