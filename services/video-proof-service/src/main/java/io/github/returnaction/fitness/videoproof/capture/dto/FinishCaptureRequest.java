package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.device.dto.BinaryTextDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Одна команда подтверждения FINAL с подписанным составом записи. */
public record FinishCaptureRequest(
    @NotNull @Valid CaptureManifest manifest,
    @NotBlank @JsonDeserialize(using = BinaryTextDeserializer.class) String signature
) {
    /** Не раскрывает подписанное сообщение. */
    @Override
    public String toString() {
        return "FinishCaptureRequest[redacted]";
    }
}
