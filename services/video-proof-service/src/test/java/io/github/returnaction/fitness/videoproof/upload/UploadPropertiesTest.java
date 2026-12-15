package io.github.returnaction.fitness.videoproof.upload;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.returnaction.fitness.videoproof.upload.configuration.UploadProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class UploadPropertiesTest {
    @EnableConfigurationProperties(UploadProperties.class)
    static class Settings {}

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(Settings.class)
        .withPropertyValues("video-proof.upload.max-parts-per-request=5");

    @ParameterizedTest
    @ValueSource(strings = {"0ms", "5001ms"})
    void rejectsInvalidBudget(String value) {
        context.withPropertyValues("video-proof.upload.verification-timeout=" + value)
            .run(started -> assertThat(started.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class));
    }

    @Test
    void acceptsShorterStorageBudget() {
        context.withPropertyValues("video-proof.upload.verification-timeout=1500ms")
            .run(started -> assertThat(started.getBean(UploadProperties.class).verificationTimeout())
                .isEqualTo(Duration.ofMillis(1500)));
    }
}
