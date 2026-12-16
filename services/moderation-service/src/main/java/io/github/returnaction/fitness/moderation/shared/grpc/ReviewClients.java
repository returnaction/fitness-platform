package io.github.returnaction.fitness.moderation.shared.grpc;

import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ChallengeReviewAdmissionGrpc;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.VideoProofAnalysisGrpc;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import org.springframework.stereotype.Component;

/** Поддерживает каналы Moderation к двум владельцам данных. */
@Component
public final class ReviewClients {
    private final ManagedChannel challenge;
    private final ManagedChannel videoProof;
    private final long challengeTimeout;
    private final long analysisTimeout;

    /** Использует сертификат Moderation для исходящих запросов. */
    public ReviewClients(ReviewProperties reviewProperties) throws SSLException {
        ReviewProperties.Credentials client = reviewProperties.client();
        SslContext ssl = GrpcSslContexts.forClient()
            .keyManager(new File(client.certificate()), new File(client.privateKey()))
            .trustManager(new File(client.trustCertificate()))
            .build();
        challengeTimeout = reviewProperties.challengeGrpc().deadline().toMillis();
        analysisTimeout = reviewProperties.videoProofGrpc().deadline().toMillis();
        challenge = channel(reviewProperties.challengeGrpc(), ssl);
        try {
            videoProof = channel(reviewProperties.videoProofGrpc(), ssl);
        } catch (RuntimeException failure) {
            challenge.shutdownNow();
            throw failure;
        }
    }

    /** Создаёт отдельный канал с проверкой имени получателя. */
    private static ManagedChannel channel(ReviewProperties.Endpoint endpoint, SslContext ssl) {
        return NettyChannelBuilder.forAddress(endpoint.host(), endpoint.port()).sslContext(ssl).build();
    }

    /** Только подтверждённый INACTIVE означает отсутствие права. Неоднозначный ответ требует повтора. */
    public boolean active(UUID admissionId, long admissionVersion, UUID submissionId, UUID taskId) {
        CheckReviewAdmissionResponse reply = ChallengeReviewAdmissionGrpc.newBlockingStub(challenge)
            .withDeadlineAfter(challengeTimeout, TimeUnit.MILLISECONDS)
            .checkReviewAdmission(CheckReviewAdmissionRequest.newBuilder()
                .setRequestId(UUID.randomUUID().toString())
                .setAdmissionId(admissionId.toString())
                .setAdmissionVersion(admissionVersion)
                .setSubmissionId(submissionId.toString())
                .setTaskId(taskId.toString())
                .build());
        if (reply.getStatus() == ReviewAdmissionStatus.ACTIVE && reply.getAdmissionVersion() == admissionVersion) {
            return true;
        }
        if (reply.getStatus() == ReviewAdmissionStatus.INACTIVE && reply.getAdmissionVersion() >= admissionVersion) {
            return false;
        }
        throw Status.UNAVAILABLE.asRuntimeException();
    }

    /** Оставляет запас на подготовку файла и остановку анализатора. */
    public CountPushUpsResponse count(CountPushUpsRequest request) {
        return VideoProofAnalysisGrpc.newBlockingStub(videoProof)
            .withDeadlineAfter(analysisTimeout, TimeUnit.MILLISECONDS).countPushUps(request);
    }

    /** Получает отдельное подтверждение для каждого события. */
    public DeliverBatchResponse deliverBatch(DeliverBatchRequest request) {
        return VideoReviewEventsGrpc.newBlockingStub(challenge)
            .withDeadlineAfter(challengeTimeout, TimeUnit.MILLISECONDS).deliverBatch(request);
    }

    /** После остановки сервиса незавершённые события останутся в Outbox. */
    @PreDestroy
    public void close() {
        challenge.shutdownNow();
        videoProof.shutdownNow();
    }
}
