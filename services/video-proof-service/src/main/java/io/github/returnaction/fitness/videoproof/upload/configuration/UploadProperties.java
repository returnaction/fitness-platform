package io.github.returnaction.fitness.videoproof.upload.configuration;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Размер партии с init и общее время ожидания хранилища в пределах 7 секунд Gateway. */
@ConfigurationProperties("video-proof.upload")
@Validated
public record UploadProperties(
    @Positive int maxPartsPerRequest,
    @NotNull @DurationMin(millis = 1) @DurationMax(seconds = 5) Duration verificationTimeout
) {
}
