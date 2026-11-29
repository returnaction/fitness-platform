package io.github.returnaction.fitness.coins.stake.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import io.github.returnaction.fitness.coins.stake.exception.*;
import io.github.returnaction.fitness.coins.stake.service.StakeReleaseService;
import io.github.returnaction.fitness.coins.stake.service.StakeReservationService;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.*;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class ChallengeCoinReservationGrpcServiceTest {
    private final StakeReleaseService release = mock(StakeReleaseService.class);
    private final StakeReservationService reserve = mock(StakeReservationService.class);
    private final ChallengeCoinReservationGrpcService grpc = new ChallengeCoinReservationGrpcService(release, reserve);
    private final UUID operation = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID challenge = UUID.randomUUID();
    private final UUID hold = UUID.randomUUID();

    @Test
    void sendsReservationResult() {
        var response = ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(operation.toString()).setOutcome(ReserveOutcome.RESERVED).setHoldId(hold.toString()).build();
        when(reserve.reserve(operation, user, challenge, 10)).thenReturn(response);
        StreamObserver<ReserveCoinsForParticipationResponse> observer = observer();
        grpc.reserveCoinsForParticipation(reserveRequest().build(), observer);
        verify(observer).onNext(response);
        verify(observer).onCompleted();
        verify(observer, never()).onError(any());
    }

    @Test
    void sendsReleaseResult() {
        var response = ReleaseReservedCoinsResponse.newBuilder()
            .setReleaseOperationId(operation.toString()).setHoldId(hold.toString()).setOutcome(ReleaseOutcome.RELEASED).build();
        when(release.release(operation, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED)).thenReturn(response);
        StreamObserver<ReleaseReservedCoinsResponse> observer = observer();
        grpc.releaseReservedCoins(releaseRequest().build(), observer);
        verify(observer).onNext(response);
        verify(observer).onCompleted();
        verify(observer, never()).onError(any());
    }

    @ParameterizedTest
    @MethodSource("invalidReserveRequests")
    void rejectsInvalidReservation(ReserveCoinsForParticipationRequest request) {
        StreamObserver<ReserveCoinsForParticipationResponse> observer = observer();
        grpc.reserveCoinsForParticipation(request, observer);
        assertError(observer, Status.Code.INVALID_ARGUMENT);
        verifyNoInteractions(reserve);
    }

    private static Stream<ReserveCoinsForParticipationRequest> invalidReserveRequests() {
        String valid = UUID.randomUUID().toString();
        var request = ReserveCoinsForParticipationRequest.newBuilder()
            .setJoinOperationId(valid).setUserId(valid).setChallengeId(valid).setAmount(1);
        return Stream.of(request.clone().setJoinOperationId("invalid").build(),
            request.clone().setUserId("invalid").build(), request.clone().setChallengeId("invalid").build(),
            request.clone().setAmount(0).build(), request.clone().setAmount(-1).build(),
            request.clone().setUserId("AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA").build());
    }

    @ParameterizedTest
    @MethodSource("invalidReleaseRequests")
    void rejectsInvalidRelease(ReleaseReservedCoinsRequest request) {
        StreamObserver<ReleaseReservedCoinsResponse> observer = observer();
        grpc.releaseReservedCoins(request, observer);
        assertError(observer, Status.Code.INVALID_ARGUMENT);
        verifyNoInteractions(release);
    }

    private static Stream<ReleaseReservedCoinsRequest> invalidReleaseRequests() {
        String valid = UUID.randomUUID().toString();
        var request = ReleaseReservedCoinsRequest.newBuilder().setReleaseOperationId(valid)
            .setHoldId(valid).setChallengeId(valid).setReason(ReleaseReason.JOIN_NOT_CONFIRMED);
        return Stream.of(request.clone().setReleaseOperationId("invalid").build(),
            request.clone().setHoldId("invalid").build(), request.clone().setChallengeId("invalid").build(),
            request.clone().setReason(ReleaseReason.RELEASE_REASON_UNSPECIFIED).build(),
            request.clone().setReasonValue(999).build());
    }

    @ParameterizedTest
    @MethodSource("reserveErrors")
    void mapsReservationErrors(RuntimeException error, Status.Code code) {
        when(reserve.reserve(operation, user, challenge, 10)).thenThrow(error);
        StreamObserver<ReserveCoinsForParticipationResponse> observer = observer();
        grpc.reserveCoinsForParticipation(reserveRequest().build(), observer);
        assertError(observer, code);
    }

    private static Stream<Arguments> reserveErrors() {
        return Stream.of(Arguments.of(new StakeOperationConflictException(), Status.Code.ALREADY_EXISTS),
            Arguments.of(new StakeSetClosedException(), Status.Code.FAILED_PRECONDITION),
            Arguments.of(new IllegalStateException("private detail"), Status.Code.INTERNAL));
    }

    @ParameterizedTest
    @MethodSource("releaseErrors")
    void mapsReleaseErrors(RuntimeException error, Status.Code code) {
        when(release.release(operation, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED)).thenThrow(error);
        StreamObserver<ReleaseReservedCoinsResponse> observer = observer();
        grpc.releaseReservedCoins(releaseRequest().build(), observer);
        assertError(observer, code);
    }

    private static Stream<Arguments> releaseErrors() {
        return Stream.of(Arguments.of(new StakeOperationConflictException(), Status.Code.ALREADY_EXISTS),
            Arguments.of(new StakeHoldNotFoundException(), Status.Code.NOT_FOUND),
            Arguments.of(new StakeHoldChallengeMismatchException(), Status.Code.FAILED_PRECONDITION),
            Arguments.of(new StakeHoldNotReleasableException(), Status.Code.FAILED_PRECONDITION),
            Arguments.of(new IllegalStateException("private detail"), Status.Code.INTERNAL));
    }

    private ReserveCoinsForParticipationRequest.Builder reserveRequest() {
        return ReserveCoinsForParticipationRequest.newBuilder().setJoinOperationId(operation.toString())
            .setUserId(user.toString()).setChallengeId(challenge.toString()).setAmount(10);
    }

    private ReleaseReservedCoinsRequest.Builder releaseRequest() {
        return ReleaseReservedCoinsRequest.newBuilder().setReleaseOperationId(operation.toString())
            .setHoldId(hold.toString()).setChallengeId(challenge.toString()).setReason(ReleaseReason.JOIN_NOT_CONFIRMED);
    }

    @SuppressWarnings("unchecked")
    private <T> StreamObserver<T> observer() {
        return mock(StreamObserver.class);
    }

    private <T> void assertError(StreamObserver<T> observer, Status.Code code) {
        ArgumentCaptor<Throwable> error = ArgumentCaptor.forClass(Throwable.class);
        verify(observer).onError(error.capture());
        assertThat(Status.fromThrowable(error.getValue()).getCode()).isEqualTo(code);
        assertThat(error.getValue().getMessage()).doesNotContain("private detail");
        verify(observer, never()).onNext(any());
        verify(observer, never()).onCompleted();
    }
}
