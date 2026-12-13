package io.github.returnaction.fitness.videoproof.preparation.client;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

/** Запрашивает у Challenge решение о допуске к заданию по mTLS. */
@Component
public final class ChallengeAccessClient {

    private final ManagedChannel channel;
    private final ChallengeTaskAccessServiceGrpc.ChallengeTaskAccessServiceBlockingStub stub;
    private final long timeoutMillis;
    private final Clock clock;

    /** Имя узла проверяется по сертификату сервера, клиент предъявляет сертификат Video Proof. */
    public ChallengeAccessClient(@Value("${video-proof.challenge.grpc.host}") String host,
                                 @Value("${video-proof.challenge.grpc.port}") int port,
                                 @Value("${video-proof.challenge.grpc.certificate}") String certificate,
                                 @Value("${video-proof.challenge.grpc.private-key}") String privateKey,
                                 @Value("${video-proof.challenge.grpc.trust-certificate}") String trustCertificate,
                                 @Value("${video-proof.challenge.grpc.deadline-seconds}") long deadlineSeconds,
                                 Clock clock) throws IOException {
        Assert.isTrue(deadlineSeconds > 0, "Срок ожидания Challenge должен быть положительным");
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

    /** Проверяет допуск один раз в пределах бюджета, оставшегося после чтения PostgreSQL. */
    public CheckTaskAccessResponse checkTaskAccess(UUID userId, UUID taskId, Long deadlineMillis) {
        CheckTaskAccessRequest request = CheckTaskAccessRequest.newBuilder()
            .setUserId(userId.toString())
            .setTaskId(taskId.toString())
            .build();
        long budget = deadlineMillis == null ? timeoutMillis
            : Math.min(timeoutMillis, Math.max(0, deadlineMillis) - clock.millis());
        if (budget <= 0) {
            throw new ChallengeUnavailableException();
        }

        try {
            CheckTaskAccessResponse response = stub.withDeadlineAfter(budget, TimeUnit.MILLISECONDS)
                .checkTaskAccess(request);
            validate(response);
            return response;
        } catch (StatusRuntimeException failure) {
            if (failure.getStatus().getCode() == Status.Code.NOT_FOUND) {
                throw new NoSuchElementException("Задание не найдено", failure);
            }
            throw new ChallengeUnavailableException(failure);
        } catch (IllegalArgumentException failure) {
            throw new ChallengeUnavailableException(failure);
        }
    }

    /** Не позволяет принять неполный ответ за допуск или окончательный отказ. */
    private static void validate(CheckTaskAccessResponse response) {
        if (!response.hasServerTime()) {
            throw new ChallengeUnavailableException();
        }
        Instant serverTime = instant(response.getServerTime());
        switch (response.getDecision()) {
            case ALLOWED -> {
                String id = response.getChallengeId();
                if (!response.hasDeadlineAt() || !instant(response.getDeadlineAt()).isAfter(serverTime)
                        || !UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                    throw new ChallengeUnavailableException();
                }
            }
            case UNAVAILABLE, DEADLINE_PASSED -> {
                if (response.hasDeadlineAt() || response.hasChallengeId()) {
                    throw new ChallengeUnavailableException();
                }
            }
            default -> throw new ChallengeUnavailableException();
        }
    }

    /** Instant нормализует лишние наносекунды и допускает годы вне диапазона Timestamp (1–9999). */
    private static Instant instant(Timestamp value) {
        if (value.getSeconds() < -62_135_596_800L || value.getSeconds() > 253_402_300_799L
                || value.getNanos() < 0 || value.getNanos() >= 1_000_000_000) {
            throw new ChallengeUnavailableException();
        }
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }

    /** Закрывает канал при остановке Video Proof. */
    @PreDestroy
    public void close() {
        channel.shutdownNow();
    }
}
