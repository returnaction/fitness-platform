package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.device.dto.BinaryTextDeserializer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Причина прерывания входит в подписанное сообщение. */
public record AbortCaptureRequest(
    @NotNull Reason reason,
    @NotBlank @JsonDeserialize(using = BinaryTextDeserializer.class) String signature
) {
    /** Только причины, которые клиент вправе передать через abort. */
    public enum Reason {
        USER_CANCELLED, APP_BACKGROUNDED, SCREEN_LOCKED, CAMERA_START_FAILED, CAMERA_INTERRUPTED,
        MICROPHONE_INTERRUPTED, INSUFFICIENT_STORAGE, DEVICE_OVERHEATED, NETWORK_TIMEOUT, CAPTURE_TIMEOUT,
        INITIAL_PROMPT_TIMEOUT, COMMITMENT_CONFLICT, TASK_DEADLINE_PASSED
    }

    @Override
    public String toString() {
        return "AbortCaptureRequest[redacted]";
    }
}
