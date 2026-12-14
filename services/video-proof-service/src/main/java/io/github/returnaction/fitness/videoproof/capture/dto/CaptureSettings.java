package io.github.returnaction.fitness.videoproof.capture.dto;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Снимок параметров новой попытки. При повторах читается целиком из PostgreSQL. */
@Validated
@ConfigurationProperties("video-proof.capture")
public record CaptureSettings(
    @Positive int maxDurationSeconds,
    @Positive int finishGracePeriodSeconds,
    @Positive int fragmentDurationSeconds,
    @Positive int maxCommitmentAgeSeconds,
    @Positive long maxInitSizeBytes,
    @Positive long maxMediaPartSizeBytes,
    @Positive int cameraStartTimeoutSeconds,
    @Positive int initialPromptTimeoutSeconds,
    @Positive int countdownSeconds,
    @Positive int networkTimeoutSeconds,
    @Positive int warningBeforeEndSeconds,
    @Positive int videoWidth,
    @Positive int videoHeight,
    @Positive int videoBitrate,
    @Positive int audioBitrate,
    @Positive int frameRate
) {
}
