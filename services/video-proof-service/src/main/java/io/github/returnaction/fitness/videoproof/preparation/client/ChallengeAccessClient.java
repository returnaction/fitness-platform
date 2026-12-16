package io.github.returnaction.fitness.videoproof.preparation.client;

import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ChallengeReviewAdmissionGrpc;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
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
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Запрашивает у Challenge решение о допуске к заданию по mTLS. */
@Component
public final class ChallengeAccessClient {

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
        } catch (IllegalArgumentException invalidTimestamp) {
            throw new ChallengeUnavailableException(invalidTimestamp);
        }
    }

    /** Выполняет одну команду по mTLS. Статус gRPC нужен сценарию для выбора способа восстановления. */
    public BeginProofUploadResponse beginProofUpload(BeginProofUploadRequest request, Long deadlineMillis) {
        long timeout = resolveTimeoutMillis(deadlineMillis);
        return stub.withDeadlineAfter(timeout, TimeUnit.MILLISECONDS).beginProofUpload(request);
    }

    /** Доставляет события по тому же каналу mTLS, решение о повторе принимает отправитель Outbox. */
    public DeliverBatchResponse deliverBatch(DeliverBatchRequest request) {
        return VideoReviewEventsGrpc.newBlockingStub(channel)
            .withDeadlineAfter(timeoutMillis, TimeUnit.MILLISECONDS)
            .deliverBatch(request);
    }

    /** Проверяет актуальный допуск по каналу Video Proof без повторов и данных модератора. */
    public CheckReviewAdmissionResponse checkReviewAdmission(CheckReviewAdmissionRequest request) {
        return ChallengeReviewAdmissionGrpc.newBlockingStub(channel)
            .withDeadlineAfter(timeoutMillis, TimeUnit.MILLISECONDS)
            .checkReviewAdmission(request);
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

        switch (response.getDecision()) {
            case ALLOWED -> {
                if (!response.hasChallengeId() || !response.hasDeadlineAt()
                        || Timestamps.compare(response.getDeadlineAt(), response.getServerTime()) <= 0) {
                    throw new ChallengeUnavailableException();
                }
            }
            case UNAVAILABLE, DEADLINE_PASSED -> {
                if (response.hasDeadlineAt() || response.hasChallengeId()
                        || !Timestamps.isValid(response.getServerTime())) {
                    throw new ChallengeUnavailableException();
                }
            }
            default -> throw new ChallengeUnavailableException();
        }
        return response;
    }
}
