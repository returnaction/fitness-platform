package io.github.returnaction.fitness.challenge.review.configuration;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Настройки mTLS и ожидания DeliverBatch с запасом на анализ одной записи. */
@Validated
@ConfigurationProperties("challenge.moderation-grpc")
public record ModerationGrpcProperties(@NotBlank String host,
                                       @Min(1) @Max(65535) int port,
                                       @NotBlank String certificate,
                                       @NotBlank String privateKey,
                                       @NotBlank String trustCertificate,
                                       @Min(1) long deadlineSeconds) {
}
