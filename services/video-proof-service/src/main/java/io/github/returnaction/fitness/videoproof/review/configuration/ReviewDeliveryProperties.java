package io.github.returnaction.fitness.videoproof.review.configuration;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Ограничивает частоту проходов и размер одного gRPC-запроса для событий v1. */
@ConfigurationProperties("video-proof.challenge.review-delivery")
@Validated
public record ReviewDeliveryProperties(
    @NotNull @DurationMin(millis = 1) Duration fixedDelay,
    @Positive @Max(1000) int batchSize
) {
}
