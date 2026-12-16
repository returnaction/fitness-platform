package io.github.returnaction.fitness.moderation.shared.grpc;

import io.github.returnaction.fitness.moderation.admission.grpc.VideoReviewEventsGrpcService;
import io.github.returnaction.fitness.moderation.review.grpc.PlaybackAccessService;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.ModerationPlaybackAccessGrpc;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Управляет gRPC-сервером Moderation с обязательной взаимной проверкой TLS-сертификатов. */
@Component
public final class SecureGrpcServer implements SmartLifecycle {

    private final Server server;
    private volatile boolean running;

    /** У каждого метода один разрешённый вызывающий сервис. */
    public SecureGrpcServer(PlaybackAccessService playback,
                            VideoReviewEventsGrpcService events,
                            ReviewProperties reviewProperties) throws IOException {
        ReviewProperties.Server grpc = reviewProperties.grpc();
        ServiceAuthorizationInterceptor authorization = new ServiceAuthorizationInterceptor(
            Set.of("spiffe://fitness.local/challenge-service"),
            Set.of(VideoReviewEventsGrpc.getDeliverBatchMethod().getFullMethodName())
        );
        ServiceAuthorizationInterceptor playbackAccess = new ServiceAuthorizationInterceptor(
            Set.of("spiffe://fitness.local/video-proof-service"),
            Set.of(ModerationPlaybackAccessGrpc.getCheckPlaybackAccessMethod().getFullMethodName())
        );
        server = NettyServerBuilder.forAddress(new InetSocketAddress(grpc.address(), grpc.port()))
            .sslContext(GrpcSslContexts.forServer(new File(grpc.certificate()), new File(grpc.privateKey()))
                .trustManager(new File(grpc.trustCertificate()))
                .clientAuth(ClientAuth.REQUIRE)
                .build())
            .addService(ServerInterceptors.intercept(events, authorization))
            .addService(ServerInterceptors.intercept(playback, playbackAccess))
            .build();
    }

    /** Останавливает запуск приложения, если сервер не смог открыть порт. */
    @Override
    public void start() {
        try {
            server.start();
            running = true;
        } catch (IOException | RuntimeException exception) {
            server.shutdownNow();
            throw new IllegalStateException("Could not start secure gRPC server", exception);
        }
    }

    /** Даёт текущим вызовам до пяти секунд на завершение. */
    @Override
    public void stop() {
        server.shutdown();
        try {
            if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException exception) {
            server.shutdownNow();
            Thread.currentThread().interrupt();
        }
        running = false;
    }

    /** Сообщает Spring, запущен ли сервер. */
    @Override
    public boolean isRunning() {
        return running;
    }
}
