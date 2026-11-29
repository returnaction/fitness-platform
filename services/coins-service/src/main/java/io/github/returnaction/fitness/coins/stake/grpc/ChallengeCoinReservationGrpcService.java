package io.github.returnaction.fitness.coins.stake.grpc;

import io.github.returnaction.fitness.coins.shared.grpc.GrpcUuid;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldChallengeMismatchException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotFoundException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotReleasableException;
import io.github.returnaction.fitness.coins.stake.exception.StakeOperationConflictException;
import io.github.returnaction.fitness.coins.stake.exception.StakeSetClosedException;
import io.github.returnaction.fitness.coins.stake.service.StakeReleaseService;
import io.github.returnaction.fitness.coins.stake.service.StakeReservationService;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ChallengeCoinReservationServiceGrpc;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsRequest;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationRequest;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Принимает запросы Challenge на резервирование и возврат ставки.
 */
@Component
@RequiredArgsConstructor
public class ChallengeCoinReservationGrpcService extends
    ChallengeCoinReservationServiceGrpc.ChallengeCoinReservationServiceImplBase {

    private final StakeReleaseService stakeReleaseService;
    private final StakeReservationService stakeReservationService;

    /**
     * Принимает запрос Challenge на резервирование ставки.
     * Проверяет данные, передаёт их сервису резервирования и отправляет ответ.
     */
    @Override
    public void reserveCoinsForParticipation(ReserveCoinsForParticipationRequest request,
                                             StreamObserver<ReserveCoinsForParticipationResponse> responseObserver) {
        UUID joinOperationId;
        UUID userId;
        UUID challengeId;

        try {
            joinOperationId = GrpcUuid.parse(request.getJoinOperationId());
            userId = GrpcUuid.parse(request.getUserId());
            challengeId = GrpcUuid.parse(request.getChallengeId());

            if (request.getAmount() <= 0) throw new IllegalArgumentException("Amount must be positive");
        } catch (IllegalArgumentException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT.withDescription("Invalid UUID or amount")
                .asRuntimeException()
            );

            return;
        }

        try {
            ReserveCoinsForParticipationResponse response =
                stakeReservationService.reserve(joinOperationId, userId, challengeId, request.getAmount());

            responseObserver.onNext(response);
            responseObserver.onCompleted();

        } catch (StakeOperationConflictException exception) {
            responseObserver.onError(
                Status.ALREADY_EXISTS
                    .withDescription("operation_id_conflict")
                    .asRuntimeException()
            );
        } catch (StakeSetClosedException exception) {
            responseObserver.onError(
                Status.FAILED_PRECONDITION
                    .withDescription("stake_set_sealed")
                    .asRuntimeException()
            );
        } catch (RuntimeException exception) {
            responseObserver.onError(
                Status.INTERNAL
                    .withDescription("Reservation failed")
                    .asRuntimeException()
            );
        }
    }

    /**
     * Принимает запрос Challenge на возврат зарезервированной ставки.
     * Проверяет данные, передаёт их сервису возврата и отправляет ответ.
     */
    @Override
    public void releaseReservedCoins(ReleaseReservedCoinsRequest request,
                                     StreamObserver<ReleaseReservedCoinsResponse> responseObserver) {
        UUID releaseOperationId;
        UUID holdId;
        UUID challengeId;

        try {
            releaseOperationId = GrpcUuid.parse(request.getReleaseOperationId());
            holdId = GrpcUuid.parse(request.getHoldId());
            challengeId = GrpcUuid.parse(request.getChallengeId());

            if (request.getReason() == ReleaseReason.RELEASE_REASON_UNSPECIFIED
                || request.getReason() == ReleaseReason.UNRECOGNIZED) {
                throw new IllegalArgumentException("Invalid release reason");
            }

        } catch (IllegalArgumentException exception) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                .withDescription("Invalid UUID or release reason")
                .asRuntimeException());
            return;
        }

        try {
            ReleaseReservedCoinsResponse response = stakeReleaseService.release(
                releaseOperationId, holdId, challengeId, request.getReason());
            responseObserver.onNext(response);
            responseObserver.onCompleted();
        } catch (StakeOperationConflictException exception) {
            responseObserver.onError(Status.ALREADY_EXISTS
                .withDescription("operation_id_conflict").asRuntimeException());
        } catch (StakeHoldNotFoundException exception) {
            responseObserver.onError(Status.NOT_FOUND
                .withDescription("hold_not_found").asRuntimeException());
        } catch (StakeHoldChallengeMismatchException exception) {
            responseObserver.onError(Status.FAILED_PRECONDITION
                .withDescription("hold_challenge_mismatch").asRuntimeException());
        } catch (StakeHoldNotReleasableException exception) {
            responseObserver.onError(Status.FAILED_PRECONDITION
                .withDescription("hold_not_releasable").asRuntimeException());
        } catch (RuntimeException exception) {
            responseObserver.onError(Status.INTERNAL
                .withDescription("Release failed").asRuntimeException());
        }
    }

}
