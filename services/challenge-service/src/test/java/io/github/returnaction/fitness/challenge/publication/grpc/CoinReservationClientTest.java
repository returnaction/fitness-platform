package io.github.returnaction.fitness.challenge.publication.grpc;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.assertj.core.api.Assertions.assertThat;

import io.grpc.ManagedChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

class CoinReservationClientTest {

    @Test
    void closesChannelWhenSpringContextStops() {
        ManagedChannel channel = mock(ManagedChannel.class);
        try (var context = new AnnotationConfigApplicationContext()) {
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
        try (var reader = Files.newBufferedReader(root.resolve("services/challenge-service/.env"))) {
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
        try (var context = new AnnotationConfigApplicationContext()) {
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
}
