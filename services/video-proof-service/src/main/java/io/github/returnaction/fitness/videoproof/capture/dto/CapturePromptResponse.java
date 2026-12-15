package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import java.time.Instant;
import java.util.UUID;

/** Сохранённая подсказка для одного из двух действий игрока. */
public record CapturePromptResponse(
    UUID promptId,
    CapturePromptPhase phase,
    CaptureAction action,
    Instant issuedAt
) {
}
