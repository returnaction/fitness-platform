package io.github.returnaction.fitness.challenge.publication.client.coins;

import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ChallengeCoinReservationServiceGrpc;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsRequest;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationRequest;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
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


    /**
     * Создаёт защищённый канал к Coins. Для взаимной проверки сервисов использует доверенный сертификат,
     * клиентский сертификат Challenge и его ключ.
     */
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

    /**
     * Подключает клиент команд к уже готовому gRPC-каналу и задаёт предельное время ожидания ответа.
     */
    CoinReservationClient(ManagedChannel channel, long deadlineSeconds) {
        this.channel = channel;
        this.stub = ChallengeCoinReservationServiceGrpc.newBlockingStub(channel);
        this.deadlineSeconds = deadlineSeconds;
    }

    /**
     * Закрывает gRPC-канал при остановке приложения.
     */
    @PreDestroy
    public void close() {
        this.channel.shutdownNow();
    }

    /**
     * Просит Coins зарезервировать ставку автора.
     *
     * <ol>
     *   <li>Включает в команду ID операции, автора, будущего челленджа и сумму ставки.</li>
     *   <li>Вызывает Coins с ограничением времени ожидания.</li>
     *   <li>Сверяет ответ с отправленной командой перед передачей результата сервису публикации.</li>
     * </ol>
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
        return validateReserve(request.getJoinOperationId(), result);
    }

    /**
     * Сверяет ID команды. Coins передаёт поле holdId только при успешном резервировании.
     */
    static ReserveCoinsForParticipationResponse validateReserve(String joinOperationId,
                                                               ReserveCoinsForParticipationResponse result) {
        boolean validOutcome = switch (result.getOutcome()) {
            case RESERVED -> result.hasHoldId();
            case INSUFFICIENT_FUNDS, ACTIVE_HOLD_EXISTS -> !result.hasHoldId();
            default -> false;
        };
        if (!validOutcome || !joinOperationId.equalsIgnoreCase(result.getJoinOperationId())) {
            throw new InvalidCoinsResponseException();
        }
        return result;
    }

    /**
     * Просит Coins вернуть ставку.
     *
     * <ol>
     *   <li>Передаёт ID команды возврата, резерва и челленджа вместе с причиной.</li>
     *   <li>Ждёт ответ в пределах заданного времени.</li>
     *   <li>Проверяет, что Coins подтвердил возврат именно этой команды и этого резерва.</li>
     * </ol>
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
        return validateRelease(request.getReleaseOperationId(), request.getHoldId(), result);
    }

    /**
     * Принимает подтверждение возврата только при совпадении обоих ID и результате {@code RELEASED}.
     */
    static ReleaseReservedCoinsResponse validateRelease(String releaseOperationId, String holdId,
                                                        ReleaseReservedCoinsResponse result) {
        if (!releaseOperationId.equalsIgnoreCase(result.getReleaseOperationId())
            || !holdId.equalsIgnoreCase(result.getHoldId())
            || result.getOutcome() != io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome.RELEASED) {
            throw new InvalidCoinsResponseException();
        }
        return result;
    }

    /** Возвращает код постоянной ошибки Coins. При временной ошибке возвращает null. */
    public static String permanentErrorCode(Status status) {
        return switch (status.getCode()) {
            case UNAVAILABLE, DEADLINE_EXCEEDED, INTERNAL, UNKNOWN, CANCELLED, ABORTED, RESOURCE_EXHAUSTED -> null;
            case FAILED_PRECONDITION -> switch (status.getDescription()) {
                case "hold_challenge_mismatch", "hold_not_releasable", "stake_set_sealed" -> status.getDescription();
                case null, default -> "failed_precondition";
            };
            case ALREADY_EXISTS -> "operation_id_conflict";
            case NOT_FOUND -> "hold_not_found";
            default -> status.getCode().name().toLowerCase(Locale.ROOT);
        };
    }
}
