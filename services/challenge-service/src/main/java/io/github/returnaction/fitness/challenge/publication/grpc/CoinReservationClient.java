package io.github.returnaction.fitness.challenge.publication.grpc;

import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ChallengeCoinReservationServiceGrpc;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsRequest;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationRequest;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;


/**
 * Подключается к Coins для резервирования и возврата ставки.
 */
@Component
public class CoinReservationClient {

    private final ManagedChannel channel;
    private final ChallengeCoinReservationServiceGrpc.ChallengeCoinReservationServiceBlockingStub stub;
    private final long deadlineSeconds;


    @Autowired
    public CoinReservationClient(@Value("${challenge.coins-grpc.host}") String host,
                                 @Value("${challenge.coins-grpc.port}") int port,
                                 @Value("${challenge.coins-grpc.certificate}") String certificate,
                                 @Value("${challenge.coins-grpc.private-key}") String privateKey,
                                 @Value("${challenge.coins-grpc.trust-certificate}") String trustCertificate,
                                 @Value("${challenge.coins-grpc.deadline-seconds}") long deadlineSeconds)
        throws IOException {
        this(NettyChannelBuilder.forAddress(host, port)
            .sslContext(GrpcSslContexts.forClient()
                .trustManager(new File(trustCertificate))
                .keyManager(new File(certificate), new File(privateKey))
                .build())
            .build(), deadlineSeconds);
    }

    CoinReservationClient(ManagedChannel channel, long deadlineSeconds) {
        this.channel = channel;
        this.stub = ChallengeCoinReservationServiceGrpc.newBlockingStub(channel);
        this.deadlineSeconds = deadlineSeconds;
    }

    @PreDestroy
    public void close() {
        this.channel.shutdownNow();
    }

    /**
     * Просит Coins зарезервировать ставку пользователя.
     */
    public ReserveCoinsForParticipationResponse reserve(UUID joinOperationId,
                                                        UUID userId,
                                                        UUID challengeId,
                                                        long amount) {

        ReserveCoinsForParticipationRequest request = ReserveCoinsForParticipationRequest.newBuilder()
            .setJoinOperationId(joinOperationId.toString())
            .setUserId(userId.toString())
            .setChallengeId(challengeId.toString())
            .setAmount(amount)
            .build();

        ReserveCoinsForParticipationResponse result =
            stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS).reserveCoinsForParticipation(request);
        return validateReserve(joinOperationId, result);
    }

    static ReserveCoinsForParticipationResponse validateReserve(UUID joinOperationId, ReserveCoinsForParticipationResponse result) {
        boolean validOutcome = switch (result.getOutcome()) {
            case RESERVED -> result.hasHoldId() && isUuid(result.getHoldId());
            case INSUFFICIENT_FUNDS, ACTIVE_HOLD_EXISTS -> !result.hasHoldId();
            default -> false;
        };
        if (!validOutcome || !joinOperationId.toString().equalsIgnoreCase(result.getJoinOperationId())) {
            throw new InvalidCoinsResponseException();
        }
        return result;
    }

    /**
     * Просит Coins вернуть ранее зарезервированную ставку.
     */
    public ReleaseReservedCoinsResponse release(UUID releaseOperationId,
                                                UUID holdId,
                                                UUID challengeId,
                                                ReleaseReason reason) {
        ReleaseReservedCoinsRequest request = ReleaseReservedCoinsRequest.newBuilder()
            .setReleaseOperationId(releaseOperationId.toString())
            .setHoldId(holdId.toString())
            .setChallengeId(challengeId.toString())
            .setReason(reason)
            .build();

        ReleaseReservedCoinsResponse result =
            stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS).releaseReservedCoins(request);
        return validateRelease(releaseOperationId, holdId, result);
    }

    static ReleaseReservedCoinsResponse validateRelease(UUID releaseOperationId, UUID holdId,
                                                        ReleaseReservedCoinsResponse result) {
        if (!releaseOperationId.toString().equalsIgnoreCase(result.getReleaseOperationId())
            || !holdId.toString().equalsIgnoreCase(result.getHoldId())
            || result.getOutcome() != io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome.RELEASED) {
            throw new InvalidCoinsResponseException();
        }
        return result;
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
