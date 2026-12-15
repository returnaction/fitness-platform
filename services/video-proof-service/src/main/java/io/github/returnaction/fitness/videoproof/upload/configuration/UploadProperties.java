package io.github.returnaction.fitness.videoproof.upload.configuration;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Общий лимит одной партии, включая init. */
@ConfigurationProperties("video-proof.upload")
@Validated
public record UploadProperties(@Positive int maxPartsPerRequest) {
}
