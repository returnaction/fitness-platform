package io.github.returnaction.fitness.videoproof.upload.configuration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Размеры партий передач и задержки после прохода задач восстановления. */
@ConfigurationProperties("video-proof.upload.recovery")
@Validated
public record UploadRecoveryProperties(
    @NotNull @DurationMin(millis = 1) Duration deadlineDelay,
    @Positive int deadlineBatchSize,
    @NotNull @DurationMin(millis = 1) Duration verificationDelay,
    @Positive int verificationBatchSize,
    @NotNull @DurationMin(millis = 1) Duration maxRetryDelay
) {
    /** Повтор не должен быть назначен раньше следующего обычного прохода. */
    @AssertTrue
    public boolean isRetryRangeValid() {
        return verificationDelay == null || maxRetryDelay == null || maxRetryDelay.compareTo(verificationDelay) >= 0;
    }
}
