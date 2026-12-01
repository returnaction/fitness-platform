package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.grpc.Status;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class PublicationReleaseTest {
    private final ChallengeCreationOperationRepository operations = mock();
    private final CoinReservationClient coins = mock();
    private final PublicationTransactionService transactions = mock();
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private final ChallengePublicationService publication = new ChallengePublicationService(
        operations, mock(), mock(), coins, mock(), transactions);
    private final ChallengeCreationOperationEntity operation = new ChallengeCreationOperationEntity(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), new byte[32], UUID.randomUUID(), "{}", now);

    @Test
    void retriesTheSameReleaseAndStopsForReviewOnAnInvalidReply() {
        operation.reserved(UUID.randomUUID(), now);
        operation.beginRelease(now);
        UUID id = operation.getId();
        when(operations.findById(id)).thenReturn(Optional.of(operation));
        when(transactions.tryStartAttempt(id, ChallengeCreationOperationState.RELEASING)).thenReturn(Optional.of(operation));
        when(coins.release(operation.getReleaseOperationId(), operation.getHoldId(), operation.getChallengeId(),
            ReleaseReason.JOIN_NOT_CONFIRMED)).thenThrow(Status.UNAVAILABLE.asRuntimeException())
            .thenThrow(new InvalidCoinsResponseException());

        publication.resumePublication(id);
        verify(transactions).tryStartAttempt(id, ChallengeCreationOperationState.RELEASING);
        verifyNoMoreInteractions(transactions);

        publication.resumePublication(id);
        verify(transactions).requireReview(id, ChallengeCreationOperationState.RELEASING, "invalid_coins_response");
        verify(transactions, never()).confirmRelease(id);
        verify(coins, times(2)).release(operation.getReleaseOperationId(), operation.getHoldId(),
            operation.getChallengeId(), ReleaseReason.JOIN_NOT_CONFIRMED);
    }
}
