package io.github.returnaction.fitness.videoproof.playback.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Параметры клиента должны быть полными до открытия канала. */
class ModerationGrpcPropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(Settings.class)
        .withPropertyValues(
            "video-proof.moderation-grpc.host=localhost",
            "video-proof.moderation-grpc.port=9095",
            "video-proof.moderation-grpc.certificate=client.pem",
            "video-proof.moderation-grpc.private-key=client.key",
            "video-proof.moderation-grpc.trust-certificate=ca.pem",
            "video-proof.moderation-grpc.deadline-seconds=5"
        );

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ModerationGrpcProperties.class)
    static class Settings {
    }

    @Test
    void acceptsValidSettings() {
        context.run(application -> assertThat(application).hasSingleBean(ModerationGrpcProperties.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"host=", "port=0", "port=65536", "private-key=", "certificate=",
        "trust-certificate=", "deadline-seconds=0"})
    void rejectsInvalidSettings(String invalid) {
        context.withPropertyValues("video-proof.moderation-grpc." + invalid)
            .run(application -> assertThat(application).hasFailed());
    }
}
