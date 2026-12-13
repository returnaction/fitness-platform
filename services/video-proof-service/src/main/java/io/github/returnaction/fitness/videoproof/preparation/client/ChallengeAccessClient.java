package io.github.returnaction.fitness.videoproof.preparation.client;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.videoproof.preparation.exception.TaskNotFoundException;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Запрашивает у Challenge решение о допуске к заданию по mTLS. */
@Component
public final class ChallengeAccessClient {

    // Диапазон google.protobuf.Timestamp от начала 0001 года до конца 9999 года в UTC.
    private static final long MIN_TIMESTAMP_SECONDS = -62_135_596_800L;
    private static final long MAX_TIMESTAMP_SECONDS = 253_402_300_799L;
    private static final int NANOS_PER_SECOND = 1_000_000_000;

    private final ManagedChannel channel;
    private final ChallengeTaskAccessServiceGrpc.ChallengeTaskAccessServiceBlockingStub stub;
    private final long timeoutMillis;
    private final Clock clock;

    /** Имя узла проверяется по сертификату сервера, клиент предъявляет сертификат Video Proof. */
    public ChallengeAccessClient(@Value("${video-proof.challenge-grpc.host}") String host,
                                 @Value("${video-proof.challenge-grpc.port}") int port,
                                 @Value("${video-proof.challenge-grpc.certificate}") String certificate,
                                 @Value("${video-proof.challenge-grpc.private-key}") String privateKey,
                                 @Value("${video-proof.challenge-grpc.trust-certificate}") String trustCertificate,
                                 @Value("${video-proof.challenge-grpc.deadline-seconds}") long deadlineSeconds,
                                 Clock clock) throws IOException {
        if (deadlineSeconds <= 0) {
            throw new IllegalArgumentException("Срок ожидания Challenge должен быть положительным");
        }

        this.clock = clock;
        this.timeoutMillis = TimeUnit.SECONDS.toMillis(deadlineSeconds);
        this.channel = NettyChannelBuilder.forAddress(host, port)
            .disableRetry()
            .sslContext(GrpcSslContexts.forClient()
                .trustManager(new File(trustCertificate))
                .keyManager(new File(certificate), new File(privateKey))
                .build())
            .build();
        this.stub = ChallengeTaskAccessServiceGrpc.newBlockingStub(channel);
    }

    /** Закрывает gRPC-канал при остановке Video Proof. */
    @PreDestroy
    public void close() {
        channel.shutdownNow();
    }

    /** Проверяет допуск один раз после окончания транзакции чтения. */
    public CheckTaskAccessResponse checkTaskAccess(UUID userId, UUID taskId, Long deadlineMillis) {
        CheckTaskAccessRequest request = CheckTaskAccessRequest.newBuilder()
            .setUserId(userId.toString())
            .setTaskId(taskId.toString())
            .build();

        long timeout = resolveTimeoutMillis(deadlineMillis);
        try {
            CheckTaskAccessResponse response = stub.withDeadlineAfter(timeout, TimeUnit.MILLISECONDS)
                .checkTaskAccess(request);
            return validateResponse(response);
        } catch (StatusRuntimeException failure) {
            if (failure.getStatus().getCode() == Status.Code.NOT_FOUND) {
                throw new TaskNotFoundException(failure);
            }
            throw new ChallengeUnavailableException(failure);
        }
    }

    /** Ограничивает ожидание Challenge оставшимся временем запроса Gateway. */
    private long resolveTimeoutMillis(Long deadlineMillis) {
        if (deadlineMillis == null) {
            return timeoutMillis;
        }

        long now = clock.millis();
        if (deadlineMillis <= now) {
            throw new ChallengeUnavailableException();
        }

        return Math.min(timeoutMillis, deadlineMillis - now);
    }

    /** Только при допуске Challenge передаёт идентификатор турнира и срок задания. */
    private static CheckTaskAccessResponse validateResponse(CheckTaskAccessResponse response) {
        if (!response.hasServerTime()) {
            throw new ChallengeUnavailableException();
        }

        Instant serverTime = instant(response.getServerTime());
        switch (response.getDecision()) {
            case ALLOWED -> {
                if (!response.hasDeadlineAt() || !instant(response.getDeadlineAt()).isAfter(serverTime)) {
                    throw new ChallengeUnavailableException();
                }
                validateChallengeId(response.getChallengeId());
            }
            case UNAVAILABLE, DEADLINE_PASSED -> {
                if (response.hasDeadlineAt() || response.hasChallengeId()) {
                    throw new ChallengeUnavailableException();
                }
            }
            default -> throw new ChallengeUnavailableException();
        }
        return response;
    }

    /** В ответе gRPC ожидаем полный UUID турнира. */
    private static void validateChallengeId(String id) {
        try {
            if (!UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                throw new ChallengeUnavailableException();
            }
        } catch (IllegalArgumentException failure) {
            throw new ChallengeUnavailableException(failure);
        }
    }

    /** Instant допускает более широкий диапазон и нормализует лишние наносекунды. */
    private static Instant instant(Timestamp value) {
        if (value.getSeconds() < MIN_TIMESTAMP_SECONDS || value.getSeconds() > MAX_TIMESTAMP_SECONDS
                || value.getNanos() < 0 || value.getNanos() >= NANOS_PER_SECOND) {
            throw new ChallengeUnavailableException();
        }
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }
}
