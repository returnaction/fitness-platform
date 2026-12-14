package io.github.returnaction.fitness.challenge.shared.grpc;

import io.github.returnaction.fitness.challenge.access.grpc.ChallengeTaskAccessGrpcService;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Управляет gRPC-сервером Challenge с обязательной взаимной проверкой TLS-сертификатов. */
@Component
public final class SecureGrpcServer implements SmartLifecycle {

    private final Server server;
    private volatile boolean running;

    /** Загружает ключи и разрешает Video Proof проверку допуска и выдачу разрешения. */
    public SecureGrpcServer(ChallengeTaskAccessGrpcService service,
                            @Value("${challenge.grpc.address}") String address,
                            @Value("${challenge.grpc.port}") int port,
                            @Value("${challenge.grpc.certificate}") String certificate,
                            @Value("${challenge.grpc.private-key}") String privateKey,
                            @Value("${challenge.grpc.trust-certificate}") String trustCertificate) throws IOException {
        if (port < 1 || port > 65535 || address.isBlank()) {
            throw new IllegalArgumentException("Invalid gRPC address or port");
        }

        ServiceAuthorizationInterceptor authorization = new ServiceAuthorizationInterceptor(
            "spiffe://fitness.local/video-proof-service",
            Set.of(ChallengeTaskAccessServiceGrpc.getCheckTaskAccessMethod().getFullMethodName(),
                ChallengeTaskAccessServiceGrpc.getBeginProofUploadMethod().getFullMethodName())
        );
        server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
            .sslContext(GrpcSslContexts.forServer(new File(certificate), new File(privateKey))
                .trustManager(new File(trustCertificate))
                .clientAuth(ClientAuth.REQUIRE)
                .build())
            .addService(ServerInterceptors.intercept(service, authorization))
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
