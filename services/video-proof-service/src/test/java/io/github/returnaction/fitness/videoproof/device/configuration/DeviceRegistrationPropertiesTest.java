package io.github.returnaction.fitness.videoproof.device.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Проверяет отказ при запуске с некорректными параметрами регистрации. */
class DeviceRegistrationPropertiesTest {
    @EnableConfigurationProperties(DeviceRegistrationProperties.class)
    static class RegistrationConfiguration {}

    @ParameterizedTest
    @CsvSource({
        "challenge-ttl,0s,challengeTtl",
        "challenge-ttl,1500ns,challengeTtlMicrosecondAligned",
        "max-requests-per-hour,0,maxRequestsPerHour",
        "max-registrations-per-minute,0,maxRegistrationsPerMinute",
        "retention,59m,retention",
        "cleanup-interval,-1s,cleanupInterval",
        "cleanup-interval,0s,cleanupInterval",
        "cleanup-batch-size,0,cleanupBatchSize"
    })
    void rejectsInvalidSettings(String property, String value, String field) {
        new ApplicationContextRunner().withUserConfiguration(RegistrationConfiguration.class)
            .withPropertyValues("video-proof.device-registration.challenge-ttl=5m",
                "video-proof.device-registration.max-requests-per-hour=10",
                "video-proof.device-registration.max-registrations-per-minute=10",
                "video-proof.device-registration.retention=24h",
                "video-proof.device-registration.cleanup-interval=1h",
                "video-proof.device-registration.cleanup-batch-size=100")
            .withPropertyValues("video-proof.device-registration." + property + "=" + value)
            .run(context -> assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(BindValidationException.class)
                .hasStackTraceContaining(field));
    }
}
