package io.github.returnaction.fitness.videoproof.shared.grpc;

import io.github.returnaction.fitness.videoproof.analysis.grpc.VideoProofAnalysisGrpcService;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Принимает внутренние вызовы Video Proof с обязательной взаимной проверкой TLS-сертификатов. */
@Component
@Profile("!test")
public final class SecureGrpcServer implements SmartLifecycle {

    private final Server server;
    private volatile boolean running;

    /** Открывает CountPushUps и при выключенном анализе, чтобы Moderation могла получить NO_ESTIMATE. */
    public SecureGrpcServer(VideoProofAnalysisGrpcService videoProofAnalysisGrpcService,
                            @Value("${video-proof.grpc.address}") String address,
                            @Value("${video-proof.grpc.port}") int port,
                            @Value("${video-proof.grpc.certificate}") String certificate,
                            @Value("${video-proof.grpc.private-key}") String privateKey,
                            @Value("${video-proof.grpc.trust-certificate}") String trustCertificate) throws IOException {
        if (port < 1 || port > 65535 || address.isBlank()) {
            throw new IllegalArgumentException("Invalid gRPC address or port");
        }
        server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
            .sslContext(GrpcSslContexts.forServer(new File(certificate), new File(privateKey))
                .trustManager(new File(trustCertificate))
                .clientAuth(ClientAuth.REQUIRE)
                .build())
            .addService(ServerInterceptors.intercept(videoProofAnalysisGrpcService, new ServiceAuthorizationInterceptor()))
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
