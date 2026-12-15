package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.device.dto.BinaryTextDeserializer;
import jakarta.validation.constraints.NotBlank;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Общая форма тела start, подтверждения INITIAL и запроса FINAL. */
public record SignedCaptureRequest(
    @NotBlank @JsonDeserialize(using = BinaryTextDeserializer.class) String signature
) {
    @Override
    public String toString() {
        return "SignedCaptureRequest[redacted]";
    }
}
