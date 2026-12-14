package io.github.returnaction.fitness.challenge.publication.client.coins;

import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import io.grpc.stub.StreamObserver;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.*;
import java.io.BufferedReader;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

class CoinReservationClientTest {

    @Test
    void rejectsMalformedReserveReplies() {
        String id = UUID.randomUUID().toString();
        ReserveCoinsForParticipationResponse reserved = ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(id)
            .setOutcome(ReserveOutcome.RESERVED)
            .setHoldId(UUID.randomUUID().toString())
            .build();
        for (ReserveCoinsForParticipationResponse reply : List.of(
                reserved.toBuilder().clearHoldId().build(),
                reserved.toBuilder().clearOutcome().build(),
                reserved.toBuilder().setOutcomeValue(999).build(),
                reserved.toBuilder().setOutcome(ReserveOutcome.INSUFFICIENT_FUNDS).build(),
                reserved.toBuilder().setOutcome(ReserveOutcome.ACTIVE_HOLD_EXISTS).build(),
                reserved.toBuilder().setJoinOperationId(UUID.randomUUID().toString()).build())) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> CoinReservationClient.validateReserve(id, reply))
                .isInstanceOf(InvalidCoinsResponseException.class);
        }
    }

    @Test
    void rejectsReleaseAcknowledgementsForDifferentCommandOrHold() {
        String command = UUID.randomUUID().toString();
        String hold = UUID.randomUUID().toString();
        ReleaseReservedCoinsResponse released = ReleaseReservedCoinsResponse.newBuilder()
            .setReleaseOperationId(command).setHoldId(hold)
            .setOutcome(ReleaseOutcome.RELEASED).build();
        List<ReleaseReservedCoinsResponse> replies = List.of(
            released.toBuilder().setReleaseOperationId(UUID.randomUUID().toString()).build(),
            released.toBuilder().setHoldId(UUID.randomUUID().toString()).build(),
            released.toBuilder().clearOutcome().build());
        for (ReleaseReservedCoinsResponse reply : replies) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                CoinReservationClient.validateRelease(command, hold, reply))
                .isInstanceOf(InvalidCoinsResponseException.class);
        }
    }

    @Test
    void closesChannelWhenSpringContextStops() {
        ManagedChannel channel = mock(ManagedChannel.class);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(CoinReservationClient.class, () -> new CoinReservationClient(channel, 3));
            context.refresh();
        }
        verify(channel).shutdownNow();
    }

    @Test
    @EnabledIfSystemProperty(named = "fitness.localGrpcClientSmoke", matches = "true")
    void createsClientFromLocalSettingsAndCertificates() throws Exception {
        Path root = Path.of("../..").toAbsolutePath().normalize();
        Properties environment = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(root.resolve("services/challenge-service/.env"))) {
            environment.load(reader);
        }
        Properties settings = new Properties();
        settings.setProperty("challenge.coins-grpc.host", environment.getProperty("CHALLENGE_COINS_GRPC_HOST"));
        settings.setProperty("challenge.coins-grpc.port", environment.getProperty("CHALLENGE_COINS_GRPC_PORT"));
        settings.setProperty("challenge.coins-grpc.deadline-seconds", environment.getProperty("CHALLENGE_COINS_GRPC_DEADLINE_SECONDS"));
        settings.setProperty("challenge.coins-grpc.certificate", root.resolve(environment.getProperty("CHALLENGE_COINS_GRPC_CERTIFICATE")).toString());
        settings.setProperty("challenge.coins-grpc.private-key", root.resolve(environment.getProperty("CHALLENGE_COINS_GRPC_PRIVATE_KEY")).toString());
        settings.setProperty("challenge.coins-grpc.trust-certificate", root.resolve(environment.getProperty("CHALLENGE_COINS_GRPC_TRUST_CERTIFICATE")).toString());

        ManagedChannel channel;
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new PropertiesPropertySource("local", settings));
            context.register(CoinReservationClient.class);
            context.refresh();
            CoinReservationClient client = context.getBean(CoinReservationClient.class);
            channel = (ManagedChannel) ReflectionTestUtils.getField(client, "channel");
            assertThat(channel).isNotNull();
            assertThat(channel.isShutdown()).isFalse();
        }
        assertThat(channel.isShutdown()).isTrue();
    }

    @Test
    @EnabledIfSystemProperty(named = "fitness.localGrpcClientSmoke", matches = "true")
    void clientCallsBothMethodsThroughMutualTls() throws Exception {
        Path secrets = Path.of("../../secrets").toAbsolutePath().normalize();
        UUID operation = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        UUID hold = UUID.randomUUID();
        UUID releaseOperation = UUID.randomUUID();
        Server server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
            .sslContext(GrpcSslContexts.forServer(secrets.resolve("coins-server.crt").toFile(),
                    secrets.resolve("coins-server-pkcs8.key").toFile())
                .trustManager(secrets.resolve("ca.crt").toFile()).clientAuth(ClientAuth.REQUIRE).build())
            .addService(new ChallengeCoinReservationServiceGrpc.ChallengeCoinReservationServiceImplBase() {
                @Override
                public void reserveCoinsForParticipation(ReserveCoinsForParticipationRequest request,
                        StreamObserver<ReserveCoinsForParticipationResponse> observer) {
                    assertThat(request.getJoinOperationId()).isEqualTo(operation.toString());
                    assertThat(request.getUserId()).isEqualTo(user.toString());
                    assertThat(request.getChallengeId()).isEqualTo(challenge.toString());
                    assertThat(request.getAmount()).isEqualTo(10);
                    observer.onNext(ReserveCoinsForParticipationResponse.newBuilder()
                        .setJoinOperationId(request.getJoinOperationId()).setHoldId(hold.toString())
                        .setOutcome(ReserveOutcome.RESERVED).build());
                    observer.onCompleted();
                }

                @Override
                public void releaseReservedCoins(ReleaseReservedCoinsRequest request,
                        StreamObserver<ReleaseReservedCoinsResponse> observer) {
                    assertThat(request.getReleaseOperationId()).isEqualTo(releaseOperation.toString());
                    assertThat(request.getHoldId()).isEqualTo(hold.toString());
                    assertThat(request.getChallengeId()).isEqualTo(challenge.toString());
                    assertThat(request.getReason()).isEqualTo(ReleaseReason.JOIN_NOT_CONFIRMED);
                    observer.onNext(ReleaseReservedCoinsResponse.newBuilder()
                        .setReleaseOperationId(request.getReleaseOperationId()).setHoldId(request.getHoldId())
                        .setOutcome(ReleaseOutcome.RELEASED).build());
                    observer.onCompleted();
                }
            }).build().start();
        CoinReservationClient client = new CoinReservationClient("localhost", server.getPort(),
            secrets.resolve("challenge-client.crt").toString(), secrets.resolve("challenge-client-pkcs8.key").toString(),
            secrets.resolve("ca.crt").toString(), 3);
        try {
            assertThat(client.reserve(operation, user, challenge, 10).getHoldId()).isEqualTo(hold.toString());
            assertThat(client.release(releaseOperation, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED).getOutcome())
                .isEqualTo(ReleaseOutcome.RELEASED);
        } finally {
            client.close();
            server.shutdownNow();
            server.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
