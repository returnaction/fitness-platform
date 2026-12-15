package io.github.returnaction.fitness.videoproof.processing.configuration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Ключи будущего сборщика задаются отдельно от ключей загрузки телефона. */
@ConfigurationProperties("video-proof.processing")
@Validated
public record ProcessingProperties(
    @NotBlank String workDir,
    @NotNull @DurationMin(millis = 1) Duration dispatchDelay,
    @NotNull @DurationMin(millis = 1) Duration recoveryDelay,
    @NotNull @DurationMin(millis = 1) Duration jobTimeout,
    @NotBlank String accessKeyFile,
    @NotBlank String secretKeyFile
) {
}
