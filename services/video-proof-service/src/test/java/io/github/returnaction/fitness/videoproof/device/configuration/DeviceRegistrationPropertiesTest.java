package io.github.returnaction.fitness.videoproof.device.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Проверяет отказ при запуске с некорректными параметрами регистрации. */
class DeviceRegistrationPropertiesTest {
    @EnableConfigurationProperties(DeviceRegistrationProperties.class)
    static class RegistrationConfiguration {}

    @ParameterizedTest
    @CsvSource({
        "challenge-ttl,0s",
        "challenge-ttl,1500ns",
        "max-requests-per-hour,0",
        "retention,59m",
        "cleanup-interval,-1s",
        "cleanup-batch-size,0"
    })
    void rejectsInvalidSettings(String property, String value) {
        new ApplicationContextRunner().withUserConfiguration(RegistrationConfiguration.class)
            .withPropertyValues("video-proof.device-registration.challenge-ttl=5m",
                "video-proof.device-registration.max-requests-per-hour=10",
                "video-proof.device-registration.retention=24h",
                "video-proof.device-registration.cleanup-interval=1h",
                "video-proof.device-registration.cleanup-batch-size=100")
            .withPropertyValues("video-proof.device-registration." + property + "=" + value)
            .run(context -> assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasStackTraceContaining(property));
    }
}
