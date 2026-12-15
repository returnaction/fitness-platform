package io.github.returnaction.fitness.videoproof.submission.configuration;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Интервал восстановления разрешений и максимальный размер партии на один проход. */
@ConfigurationProperties("video-proof.challenge.authorization-recovery")
@Validated
public record AuthorizationRecoveryProperties(
    @NotNull @DurationMin(millis = 1) Duration fixedDelay,
    @Positive int batchSize
) {
}
