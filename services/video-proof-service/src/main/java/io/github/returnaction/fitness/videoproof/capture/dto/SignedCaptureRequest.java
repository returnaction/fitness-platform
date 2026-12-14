package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.device.dto.BinaryTextDeserializer;
import jakarta.validation.constraints.NotBlank;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Общая форма тела start и подтверждения подсказки. */
public record SignedCaptureRequest(
    @NotBlank @JsonDeserialize(using = BinaryTextDeserializer.class) String signature
) {
    @Override
    public String toString() {
        return "SignedCaptureRequest[redacted]";
    }
}
