package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.grpc.Status;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeCreationOperationRepository;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class PublicationReleaseTest {
    private final ChallengeCreationOperationRepository operations = mock();
    private final CoinReservationClient coins = mock();
    private final PublicationTransactionService transactions = mock();
    private final ChallengePublicationService publication = new ChallengePublicationService(
        operations, mock(), mock(), coins, mock(), transactions);

    @Test
    void retriesTheSameReleaseAndStopsForReviewOnAnInvalidReply() {
        UUID id = UUID.randomUUID();
        UUID release = UUID.randomUUID();
        UUID hold = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        ChallengeCreationOperationEntity operation = mock();
        when(operation.getId()).thenReturn(id);
        when(operation.getState()).thenReturn(ChallengeCreationOperationState.RELEASING);
        when(operation.getReleaseOperationId()).thenReturn(release);
        when(operation.getHoldId()).thenReturn(hold);
        when(operation.getChallengeId()).thenReturn(challenge);
        when(operations.findById(id)).thenReturn(Optional.of(operation));
        when(transactions.tryStartAttempt(id, ChallengeCreationOperationState.RELEASING)).thenReturn(Optional.of(operation));
        when(coins.release(release, hold, challenge,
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
