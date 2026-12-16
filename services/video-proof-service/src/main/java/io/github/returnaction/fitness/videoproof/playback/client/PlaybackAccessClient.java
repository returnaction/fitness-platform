package io.github.returnaction.fitness.videoproof.playback.client;

import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessRequest;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessResponse;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.ModerationPlaybackAccessGrpc;
import io.github.returnaction.fitness.videoproof.playback.configuration.ModerationGrpcProperties;
import io.grpc.ManagedChannel;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** Выполняет проверку доступа к конкретному MP4 через mTLS без автоматического повтора. */
@Component
public final class PlaybackAccessClient {
    private final ManagedChannel channel;

    /** Имя узла проверяется по сертификату сервера Moderation. */
    public PlaybackAccessClient(ModerationGrpcProperties moderationGrpcProperties) throws IOException {
        channel = NettyChannelBuilder.forAddress(moderationGrpcProperties.host(), moderationGrpcProperties.port())
            .disableRetry()
            .sslContext(GrpcSslContexts.forClient()
                .trustManager(new File(moderationGrpcProperties.trustCertificate()))
                .keyManager(new File(moderationGrpcProperties.certificate()), new File(moderationGrpcProperties.privateKey()))
                .build())
            .build();
    }

    /** Ограничивает один вызов оставшимся временем запроса. */
    public CheckPlaybackAccessResponse check(CheckPlaybackAccessRequest request, long timeoutMillis) {
        return ModerationPlaybackAccessGrpc.newBlockingStub(channel)
            .withDeadlineAfter(timeoutMillis, TimeUnit.MILLISECONDS)
            .checkPlaybackAccess(request);
    }

    /** Закрывает клиентский канал при остановке сервиса. */
    @PreDestroy
    public void close() {
        channel.shutdownNow();
    }
}
