package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.*;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.exception.*;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnavailableException;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeCreationOperationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChallengePublicationReplayTest {
    private final ChallengeCreationOperationRepository repository = mock();
    private final PublicationRequestFingerprint fingerprint = new PublicationRequestFingerprint(JsonMapper.builder().build());
    private final PublicationPreparationService preparation = mock();
    private final ChallengePublicationService service = new ChallengePublicationService(repository, fingerprint, preparation, mock(), mock(), mock());
    private final UUID author = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final UUID operationId = UUID.randomUUID();
    private final UUID challengeId = UUID.randomUUID();
    private final CreateChallengeRequest request = new CreateChallengeRequest("Test", null, ChallengeMode.GROUP,
        ChallengeVisibility.PUBLIC, 10L, new CreateChallengeRequest.Participants(2, 3),
        new CreateChallengeRequest.Start(ChallengeStartMode.AT_SCHEDULE, Instant.EPOCH,
            new CreateChallengeRequest.Extension(0, null)),
        List.of(new CreateChallengeRequest.Day(1, List.of(new CreateChallengeRequest.Task(
            1, (short) 1, (short) 1, "REPETITIONS", 10L)))));

    private ChallengeCreationOperationEntity saved(ChallengeCreationOperationState state) {
        ChallengeCreationOperationEntity operation = mock();
        when(operation.getState()).thenReturn(state);
        when(operation.getId()).thenReturn(operationId);
        when(operation.getChallengeId()).thenReturn(challengeId);
        when(operation.getRequestFingerprint()).thenReturn(fingerprint.calculate(request));
        when(repository.findByCreatorAndKey(author, key)).thenReturn(Optional.of(operation));
        return operation;
    }

    private PublicationResult replay(CreateChallengeRequest body) {
        return service.publish(author, key, body, "token");
    }

    @ParameterizedTest
    @EnumSource(value = ChallengeCreationOperationState.class, names = {"PENDING_RESERVE", "RESERVED", "RELEASING"})
    void returnsSavedPendingOperationAfterDeadline(ChallengeCreationOperationState state) {
        saved(state);
        PublicationResult response = replay(request);
        assertThat(response).isEqualTo(new PendingChallengeResponse(operationId));
    }

    @Test
    void returnsPublishedChallengeAfterDeadline() {
        saved(ChallengeCreationOperationState.SUCCEEDED);
        PublicationResult response = replay(request);
        assertThat(response).isEqualTo(new CreateChallengeResponse(challengeId));
    }

    @Test
    void preservesFinalFailures() {
        ChallengeCreationOperationEntity operation = saved(ChallengeCreationOperationState.FAILED);
        when(operation.getFailureCode()).thenReturn("insufficient_coins", "scheduled_start_passed");
        assertThatThrownBy(() -> replay(request)).isInstanceOf(InsufficientCoinsException.class);
        assertThatThrownBy(() -> replay(request)).isInstanceOf(ScheduledStartPassedException.class);
    }

    @Test
    void changedStakeConflictsBeforeCatalogLookup() {
        saved(ChallengeCreationOperationState.SUCCEEDED);
        CreateChallengeRequest changed = new CreateChallengeRequest(request.title(), request.description(),
            request.mode(), request.visibility(), 20L, request.participants(), request.start(), request.days());
        assertThatThrownBy(() -> replay(changed)).isInstanceOf(IdempotencyKeyConflictException.class);
        verifyNoInteractions(preparation);
    }

    @Test
    void anotherAuthorMayUseSameKey() {
        saved(ChallengeCreationOperationState.SUCCEEDED);
        UUID otherAuthor = UUID.randomUUID();
        CatalogUnavailableException unavailable = new CatalogUnavailableException();
        when(preparation.validateProgramAndCollectSnapshots(request, "token")).thenThrow(unavailable);
        assertThatThrownBy(() -> service.publish(otherAuthor, key, request, "token")).isSameAs(unavailable);
        verify(repository).findByCreatorAndKey(otherAuthor, key);
    }
}
