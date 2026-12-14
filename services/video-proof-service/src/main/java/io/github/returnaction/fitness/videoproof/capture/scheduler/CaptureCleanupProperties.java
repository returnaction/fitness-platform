package io.github.returnaction.fitness.videoproof.capture.scheduler;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Ограничивает период и число блокируемых попыток на транзакцию. */
@ConfigurationProperties("video-proof")
@Validated
public record CaptureCleanupProperties(
    @NotNull @DurationMin(millis = 1) Duration captureCleanupInterval,
    @Positive int captureCleanupBatchSize
) {
}
