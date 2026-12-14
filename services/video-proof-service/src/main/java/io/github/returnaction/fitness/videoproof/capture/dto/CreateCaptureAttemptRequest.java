package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.device.dto.ChallengeIdDeserializer;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Игрок определяется по сессии, турнир и срок возвращает Challenge. */
public record CreateCaptureAttemptRequest(
    @NotNull @JsonDeserialize(using = ChallengeIdDeserializer.class) UUID taskId,
    @NotNull @JsonDeserialize(using = ChallengeIdDeserializer.class) UUID deviceId,
    Boolean replayOnly
) {
}
