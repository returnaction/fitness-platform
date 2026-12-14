package io.github.returnaction.fitness.videoproof.device.configuration;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Параметры выдачи и хранения одноразовых значений и локальный лимит проверок устройства. */
@Validated
@ConfigurationProperties("video-proof.device-registration")
public record DeviceRegistrationProperties(
    @NotNull @DurationMin(nanos = 1_000) Duration challengeTtl,
    @Positive int maxRequestsPerHour,
    @Positive int maxRegistrationsPerMinute,
    @NotNull @DurationMin(hours = 1) Duration retention,
    @NotNull @DurationMin(nanos = 1) Duration cleanupInterval,
    @Positive int cleanupBatchSize
) {

    /** Срок в первом ответе и при чтении из PostgreSQL должен совпадать до микросекунды. */
    @AssertTrue(message = "challenge-ttl должен быть кратным микросекунде PostgreSQL")
    public boolean isChallengeTtlMicrosecondAligned() {
        return challengeTtl == null || challengeTtl.getNano() % 1_000 == 0;
    }
}
