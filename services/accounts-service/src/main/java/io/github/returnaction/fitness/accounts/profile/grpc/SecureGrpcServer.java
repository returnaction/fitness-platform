package io.github.returnaction.fitness.accounts.profile.grpc;

import io.grpc.Server;
import io.grpc.Status;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/**
 * Запускает обязательный gRPC-сервер с mTLS.
 */
@Component
public final class SecureGrpcServer implements SmartLifecycle {

    private final Server server;
    private volatile boolean running;

    public SecureGrpcServer(ProfileCreationGrpcService service, PublicProfileGrpcService publicProfiles,
        @Value("${accounts.grpc.address}") String address,
        @Value("${accounts.grpc.port}") int port,
        @Value("${accounts.grpc.certificate}") String certificate,
        @Value("${accounts.grpc.private-key}") String privateKey,
        @Value("${accounts.grpc.trust-certificate}") String trustCertificate) throws IOException {

        if (port < 1 || port > 65535 || address.isBlank()) {
            throw new IllegalArgumentException("Invalid gRPC address or port");
        }
        SslContext tls = GrpcSslContexts.forServer(new File(certificate), new File(privateKey))
            .trustManager(new File(trustCertificate)).clientAuth(ClientAuth.REQUIRE).build();
        server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
            .sslContext(tls)
            // Полный состав челленджа передаётся одним сообщением и может превышать стандартные 4 МиБ.
            .maxInboundMessageSize(Integer.MAX_VALUE)
            .addService(ServerInterceptors.intercept(service, new ProfileAuthorizationInterceptor(
                "spiffe://fitness.local/identity-service", Status.PERMISSION_DENIED)))
            .addService(ServerInterceptors.intercept(publicProfiles, new ProfileAuthorizationInterceptor(
                "spiffe://fitness.local/challenge-service", Status.UNAUTHENTICATED)))
            .build();
    }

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

    @Override
    public boolean isRunning() {
        return running;
    }
}
