package io.github.returnaction.fitness.challenge.review.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Проверяет связывание настроек канала до работы с сертификатами. */
class ModerationGrpcPropertiesTest {

    private static final String PREFIX = "challenge.moderation-grpc.";

    @EnableConfigurationProperties(ModerationGrpcProperties.class)
    static class Settings {
    }

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(Settings.class)
        .withPropertyValues(
            PREFIX + "host=localhost",
            PREFIX + "port=9095",
            PREFIX + "certificate=client.crt",
            PREFIX + "private-key=client.key",
            PREFIX + "trust-certificate=ca.crt",
            PREFIX + "deadline-seconds=1080"
        );

    @Test
    void bindsLocalAddressAndDeadline() {
        context.run(started -> {
            ModerationGrpcProperties properties = started.getBean(ModerationGrpcProperties.class);
            assertThat(properties.port()).isEqualTo(9095);
            assertThat(properties.deadlineSeconds()).isEqualTo(1080);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"host=", "port=0", "port=65536", "deadline-seconds=0", "trust-certificate="})
    void rejectsInvalidSettings(String invalid) {
        context.withPropertyValues(PREFIX + invalid)
            .run(started -> assertThat(started.getStartupFailure())
                .hasRootCauseInstanceOf(BindValidationException.class));
    }
}
