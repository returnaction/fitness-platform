package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.grpc.CoinReservationClient;
import io.grpc.StatusRuntimeException;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Service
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
        switch (operation.getState()) {
            case PENDING_RESERVE -> reserve(operation);
            case RESERVED -> transactions.finalizeReserved(id);
            case RELEASING -> release(operation);
            default -> { }
        }
    }

    private void release(ChallengeCreationOperationEntity operation) {
        try {
            var result = coins.release(operation.getReleaseOperationId(), operation.getHoldId(),
                operation.getChallengeId(), ReleaseReason.JOIN_NOT_CONFIRMED);
            if (result.getOutcome() == ReleaseOutcome.RELEASED
                && operation.getHoldId().toString().equals(result.getHoldId())
                && operation.getReleaseOperationId().toString().equals(result.getReleaseOperationId())) {
                transactions.confirmRelease(operation.getId());
            }
        } catch (StatusRuntimeException ignored) {
            // Повтор использует сохранённый ID возврата.
        }
    }

    private void reserve(ChallengeCreationOperationEntity operation) {
        var id = operation.getId();
        var payload = mapper.readValue(operation.getPublicationPayload(), PublicationPayload.class);
        try {
            var result = coins.reserve(id, operation.getCreatorUserId(), operation.getChallengeId(), payload.program().stakeAmount());
            if (!id.toString().equals(result.getJoinOperationId())) {
                return;
            }
            switch (result.getOutcome()) {
                case RESERVED -> {
                    if (result.hasHoldId()) {
                        transactions.recordReserve(id, UUID.fromString(result.getHoldId()), false);
                    }
                }
                case INSUFFICIENT_FUNDS -> {
                    if (!result.hasHoldId()) {
                        transactions.recordReserve(id, null, true);
                    }
                }
                default -> { }
            }
        } catch (StatusRuntimeException ignored) {
            // До подтверждения результата сохраняются исходная команда и срок повтора.
        }
    }
}
