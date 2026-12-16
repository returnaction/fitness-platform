package io.github.returnaction.fitness.videoproof.playback.configuration;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Адрес Moderation и клиентский ключ Video Proof для проверки доступа к просмотру. */
@Validated
@ConfigurationProperties("video-proof.moderation-grpc")
public record ModerationGrpcProperties(
    @NotBlank String host,
    @Positive @Max(65535) int port,
    @NotBlank String certificate,
    @NotBlank String privateKey,
    @NotBlank String trustCertificate,
    @Positive int deadlineSeconds
) {
}
