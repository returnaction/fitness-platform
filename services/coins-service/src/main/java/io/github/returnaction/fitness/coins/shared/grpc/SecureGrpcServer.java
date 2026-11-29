package io.github.returnaction.fitness.coins.shared.grpc;

import io.github.returnaction.fitness.coins.stake.grpc.ChallengeCoinReservationGrpcService;
import io.github.returnaction.fitness.coins.wallet.grpc.WalletCreationGrpcService;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

/**
 * Запускает обязательный gRPC-сервер с взаимной проверкой TLS-сертификатов.
 */
@Component
public final class SecureGrpcServer implements SmartLifecycle {

    private final Server server;
    private volatile boolean running;

    public SecureGrpcServer(WalletCreationGrpcService service,
                            ChallengeCoinReservationGrpcService stakeService,
                            @Value("${coins.grpc.address}") String address,
                            @Value("${coins.grpc.port}") int port,
                            @Value("${coins.grpc.certificate}") String certificate,
                            @Value("${coins.grpc.private-key}") String privateKey,
                            @Value("${coins.grpc.trust-certificate}") String trustCertificate) throws IOException {

        if (port < 1 || port > 65535 || address.isBlank()) {
            throw new IllegalArgumentException("Invalid gRPC address or port");
        }

        server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
            .sslContext(GrpcSslContexts.forServer(new File(certificate), new File(privateKey))
                .trustManager(new File(trustCertificate))
                .clientAuth(ClientAuth.REQUIRE)
                .build())
            .addService(ServerInterceptors.intercept(service,
                new ServiceAuthorizationInterceptor("spiffe://fitness.local/identity-service")))
            .addService(ServerInterceptors.intercept(stakeService,
                new ServiceAuthorizationInterceptor("spiffe://fitness.local/challenge-service")))
            .build();
    }

    @Override
    public void start() {
        try {
            server.start();
            running = true;
        } catch (IOException exception) {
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
