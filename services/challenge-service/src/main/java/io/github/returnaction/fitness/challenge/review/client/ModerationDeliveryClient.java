package io.github.returnaction.fitness.challenge.review.client;

import io.github.returnaction.fitness.challenge.review.configuration.ModerationGrpcProperties;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Выполняет вызов Moderation по mTLS с сертификатом Challenge. */
public final class ModerationDeliveryClient {

    private final ManagedChannel channel;
    private final VideoReviewEventsGrpc.VideoReviewEventsBlockingStub stub;
    private final long deadlineSeconds;

    /** Создаёт общий канал с проверкой имени сервера. */
    public ModerationDeliveryClient(ModerationGrpcProperties moderationGrpcProperties) throws IOException {
        channel = NettyChannelBuilder.forAddress(moderationGrpcProperties.host(), moderationGrpcProperties.port())
            .sslContext(GrpcSslContexts.forClient()
                .trustManager(new File(moderationGrpcProperties.trustCertificate()))
                .keyManager(new File(moderationGrpcProperties.certificate()),
                    new File(moderationGrpcProperties.privateKey()))
                .build())
            .build();
        stub = VideoReviewEventsGrpc.newBlockingStub(channel);
        deadlineSeconds = moderationGrpcProperties.deadlineSeconds();
    }

    /** Каждый вызов имеет отдельный срок ожидания. */
    public DeliverBatchResponse deliver(DeliverBatchRequest request) {
        return stub.withDeadlineAfter(deadlineSeconds, TimeUnit.SECONDS).deliverBatch(request);
    }

    /** Прерывает ожидание ответа при остановке сервиса. */
    @PreDestroy
    public void close() {
        channel.shutdownNow();
    }
}
