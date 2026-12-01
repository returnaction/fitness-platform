package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.*;
import io.github.returnaction.fitness.challenge.publication.entity.*;
import io.github.returnaction.fitness.challenge.publication.exception.*;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.ResponseEntity;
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
    private final ChallengePublicationService service = new ChallengePublicationService(repository, fingerprint, mock(), mock(), mock(), mock(), mock());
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

    private ResponseEntity<?> replay(CreateChallengeRequest body) {
        return service.replayOrCreate(author, key, body, () -> {
            throw new AssertionError("Repeat reached new publication validation or catalog");
        });
    }

    @ParameterizedTest
    @EnumSource(value = ChallengeCreationOperationState.class, names = {"PENDING_RESERVE", "RESERVED", "RELEASING"})
    void returnsSavedPendingOperationAfterDeadline(ChallengeCreationOperationState state) {
        saved(state);
        var response = replay(request);
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        assertThat(response.getBody()).isEqualTo(PendingChallengeResponse.from(operationId));
    }

    @Test
    void returnsPublishedChallengeAfterDeadline() {
        saved(ChallengeCreationOperationState.SUCCEEDED);
        var response = replay(request);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getBody()).isEqualTo(CreateChallengeResponse.from(challengeId));
    }

    @Test
    void preservesFinalFailures() {
        var operation = saved(ChallengeCreationOperationState.FAILED);
        when(operation.getFailureCode()).thenReturn("insufficient_coins", "scheduled_start_passed");
        assertThatThrownBy(() -> replay(request)).isInstanceOf(InsufficientCoinsException.class);
        assertThatThrownBy(() -> replay(request)).isInstanceOf(ScheduledStartPassedException.class);
    }

    @Test
    void changedIncompleteBodyConflictsBeforeValidation() {
        saved(ChallengeCreationOperationState.SUCCEEDED);
        var changed = new CreateChallengeRequest(null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> replay(changed)).isInstanceOf(IdempotencyKeyConflictException.class);
    }

    @Test
    void anotherAuthorMayUseSameKey() {
        saved(ChallengeCreationOperationState.SUCCEEDED);
        var otherAuthor = UUID.randomUUID();
        var response = service.replayOrCreate(otherAuthor, key, request, () -> ResponseEntity.accepted().build());
        assertThat(response.getStatusCode().value()).isEqualTo(202);
        verify(repository).findByCreatorAndKey(otherAuthor, key);
    }
}
