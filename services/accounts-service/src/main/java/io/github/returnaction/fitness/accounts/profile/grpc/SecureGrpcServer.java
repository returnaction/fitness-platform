package io.github.returnaction.fitness.accounts.profile.grpc;

import io.grpc.Server;
import io.grpc.Status;
import io.grpc.ServerServiceDefinition;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Запускает обязательный gRPC-сервер с mTLS.
 */
@Component
public final class SecureGrpcServer implements SmartLifecycle {

    private static final int CREATION_MAX_MESSAGE_BYTES = 4 * 1024 * 1024;
    private final List<Server> servers;
    private volatile boolean running;

    @Autowired
    public SecureGrpcServer(ProfileCreationGrpcService service, PublicProfileGrpcService publicProfiles,
        @Value("${accounts.grpc.address}") String address,
        @Value("${accounts.grpc.port}") int port,
        @Value("${accounts.grpc.public-profiles-port}") int publicProfilesPort,
        @Value("${accounts.grpc.certificate}") String certificate,
        @Value("${accounts.grpc.private-key}") String privateKey,
        @Value("${accounts.grpc.trust-certificate}") String trustCertificate) throws IOException {

        SslContext tls = mutualTls(certificate, privateKey, trustCertificate);
        servers = List.of(creationServer(address, port, tls, service),
            server(address, publicProfilesPort, tls, Integer.MAX_VALUE,
                ServerInterceptors.intercept(publicProfiles, new ProfileAuthorizationInterceptor(
                    "spiffe://fitness.local/challenge-service", Status.UNAUTHENTICATED))));
    }

    /** Запускает сервер только с API регистрации профиля. */
    public SecureGrpcServer(ProfileCreationGrpcService service, String address, int port, String certificate,
                            String privateKey, String trustCertificate) throws IOException {
        servers = List.of(creationServer(address, port, mutualTls(certificate, privateKey, trustCertificate), service));
    }

    /** Настраивает взаимную проверку сертификатов для обоих портов Accounts. */
    private static SslContext mutualTls(String certificate, String privateKey, String trustCertificate)
            throws IOException {
        return GrpcSslContexts.forServer(new File(certificate), new File(privateKey))
            .trustManager(new File(trustCertificate)).clientAuth(ClientAuth.REQUIRE).build();
    }

    /** Сохраняет транспортный лимит и право Identity на создание профиля. */
    private static Server creationServer(String address, int port, SslContext tls, ProfileCreationGrpcService service) {
        return server(address, port, tls, CREATION_MAX_MESSAGE_BYTES,
            ServerInterceptors.intercept(service, new IdentityAuthorizationInterceptor()));
    }

    /** Привязывает один сервис и его транспортный лимит к выделенному порту. */
    private static Server server(String address, int port, SslContext tls, int maxMessageBytes,
                                 ServerServiceDefinition service) {
        if (port < 1 || port > 65535 || address.isBlank()) {
            throw new IllegalArgumentException("Invalid gRPC address or port");
        }

        return NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
            .sslContext(tls).maxInboundMessageSize(maxMessageBytes).addService(service).build();
    }

    @Override
    public void start() {
        try {
            for (Server server : servers) {
                server.start();
            }
            running = true;
        } catch (IOException | RuntimeException exception) {
            servers.forEach(Server::shutdownNow);
            throw new IllegalStateException("Could not start secure gRPC server", exception);
        }
    }

    @Override
    public void stop() {
        servers.forEach(Server::shutdown);
        try {
            for (Server server : servers) {
                if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                    server.shutdownNow();
                }
            }
        } catch (InterruptedException exception) {
            servers.forEach(Server::shutdownNow);
            Thread.currentThread().interrupt();
        }
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
