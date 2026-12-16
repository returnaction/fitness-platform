package io.github.returnaction.fitness.challenge.access.grpc;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.access.repository.ChallengeTaskAccessRepository;
import io.github.returnaction.fitness.challenge.access.repository.ChallengeTaskAccessRepository.CameraAccess;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.proof.service.ProofAuthorizationService;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.ALLOWED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.UNAVAILABLE;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Проверяет решения и формат ответов на границе gRPC с настоящим сервисом допуска. */
@ExtendWith(MockitoExtension.class)
class ChallengeTaskAccessGrpcServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-11T12:00:00.123456789Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-11T16:05:00.123456Z");

    private final UUID userId = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();
    private final UUID challengeId = UUID.randomUUID();
    private final CheckTaskAccessRequest request = CheckTaskAccessRequest.newBuilder()
        .setUserId(userId.toString()).setTaskId(taskId.toString()).build();

    @Mock Clock clock;
    @Mock ProofAuthorizationService proofAuthorizationService;
    @Mock ChallengeTaskAccessRepository challengeTaskAccessRepo;
    @Mock CameraAccess task;
    @Mock StreamObserver<CheckTaskAccessResponse> observer;

    @ParameterizedTest
    @EnumSource(ChallengeParticipantStatus.class)
    void checksParticipationWhileDayIsOpen(ChallengeParticipantStatus status) {
        when(task.getOpensAt()).thenReturn(NOW.minusSeconds(1));
        when(task.getDeadlineAt()).thenReturn(DEADLINE);
        when(task.getChallengeStatus()).thenReturn(ChallengeStatus.ACTIVE);
        when(task.getParticipantStatus()).thenReturn(status);

        switch (status) {
            case ACTIVE, AWAITING_DECISION -> {
                when(task.getChallengeId()).thenReturn(challengeId);
                assertDecision(ALLOWED);
            }
            case JOINED, ELIMINATED, WINNER, COMPLETED -> assertDecision(UNAVAILABLE);
        }
    }

    @ParameterizedTest
    @EnumSource(value = ChallengeStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "ACTIVE")
    void requiresActiveChallengeEvenWithOpenInterval(ChallengeStatus status) {
        when(task.getOpensAt()).thenReturn(NOW);
        when(task.getDeadlineAt()).thenReturn(DEADLINE);
        when(task.getChallengeStatus()).thenReturn(status);
        when(task.getParticipantStatus()).thenReturn(ChallengeParticipantStatus.ACTIVE);
        assertDecision(UNAVAILABLE);
    }

    @Test
    void missingOpeningTimeTakesPrecedenceOverExpiredDeadline() {
        when(task.getDeadlineAt()).thenReturn(NOW);
        assertDecision(UNAVAILABLE);
    }

    @Test
    void missingDeadlineCannotGrantAccess() {
        when(task.getOpensAt()).thenReturn(NOW);
        assertDecision(UNAVAILABLE);
    }

    @Test
    void deadlineTakesPrecedenceOverParticipation() {
        when(task.getOpensAt()).thenReturn(NOW.minusSeconds(1));
        when(task.getDeadlineAt()).thenReturn(NOW);
        assertDecision(DEADLINE_PASSED);
        verify(task, never()).getParticipantStatus();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "invalid"})
    void rejectsInvalidUserIdBeforeReading(String value) {
        assertError(request.toBuilder().setUserId(value).build(), Status.Code.INVALID_ARGUMENT);
        verifyNoInteractions(clock, challengeTaskAccessRepo);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "invalid"})
    void rejectsInvalidTaskIdBeforeReading(String value) {
        assertError(request.toBuilder().setTaskId(value).build(), Status.Code.INVALID_ARGUMENT);
        verifyNoInteractions(clock, challengeTaskAccessRepo);
    }

    @Test
    void passesShortUuidsAcceptedByJavaToTheAccessCheck() {
        var input = CheckTaskAccessRequest.newBuilder()
            .setUserId("1-2-3-4-5").setTaskId("6-7-8-9-a").build();

        assertError(input, Status.Code.NOT_FOUND);
        verify(challengeTaskAccessRepo).findTaskAccess(
            UUID.fromString("00000001-0002-0003-0004-000000000005"),
            UUID.fromString("00000006-0007-0008-0009-00000000000a"));
    }

    @Test
    void absentOrForeignTaskHasNoPayload() {
        when(challengeTaskAccessRepo.findTaskAccess(userId, taskId)).thenReturn(Optional.empty());
        assertError(request, Status.Code.NOT_FOUND);
        verify(challengeTaskAccessRepo).findTaskAccess(userId, taskId);
    }

    @Test
    void readFailureIsNotABusinessDenialOrBadInput() {
        when(challengeTaskAccessRepo.findTaskAccess(userId, taskId)).thenThrow(new IllegalArgumentException());
        assertError(request, Status.Code.INTERNAL);
    }

    /** Проверяет все поля сообщения, включая отсутствие необязательных при отказах. */
    private void assertDecision(TaskAccessDecision expected) {
        when(clock.instant()).thenReturn(NOW);
        when(challengeTaskAccessRepo.findTaskAccess(userId, taskId)).thenReturn(Optional.of(task));
        grpcService().checkTaskAccess(request, observer);

        CheckTaskAccessResponse.Builder response = CheckTaskAccessResponse.newBuilder()
            .setDecision(expected)
            .setServerTime(Timestamp.newBuilder().setSeconds(NOW.getEpochSecond()).setNanos(123456789));
        if (expected == ALLOWED) {
            response.setChallengeId(challengeId.toString())
                .setDeadlineAt(Timestamp.newBuilder().setSeconds(DEADLINE.getEpochSecond()).setNanos(123456000));
        }
        verify(clock).instant();
        verify(observer).onNext(response.build());
        verify(observer).onCompleted();
        verifyNoMoreInteractions(observer);
    }

    /** При ошибке допустим только статус без сообщения с решением. */
    private void assertError(CheckTaskAccessRequest input, Status.Code code) {
        grpcService().checkTaskAccess(input, observer);
        verify(observer).onError(argThat(error -> Status.fromThrowable(error).getCode() == code));
        verifyNoMoreInteractions(observer);
    }

    private ChallengeTaskAccessGrpcService grpcService() {
        return new ChallengeTaskAccessGrpcService(new ChallengeTaskAccessService(clock, challengeTaskAccessRepo),
            proofAuthorizationService);
    }
}
