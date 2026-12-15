package io.github.returnaction.fitness.videoproof.processing.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ProcessingPropertiesTest {
    @EnableConfigurationProperties(ProcessingProperties.class)
    static class Settings {
    }

    @ParameterizedTest
    @ValueSource(strings = {"dispatch-delay=0s", "recovery-delay=-1s", "job-timeout=0ms",
        "work-dir=", "access-key-file=", "secret-key-file="})
    void rejectsInvalidSettings(String property) {
        new ApplicationContextRunner().withUserConfiguration(Settings.class).withPropertyValues(
                "video-proof.processing.dispatch-delay=5s",
                "video-proof.processing.recovery-delay=30s",
                "video-proof.processing.job-timeout=15m",
                "video-proof.processing.work-dir=target/test-video-processing",
                "video-proof.processing.access-key-file=test-only/access",
                "video-proof.processing.secret-key-file=test-only/secret",
                "video-proof.processing." + property)
            .run(started -> assertThat(started.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class));
    }
}
