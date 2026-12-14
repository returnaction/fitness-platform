package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import java.time.Instant;
import java.util.UUID;

/** Подсказка, сохранённая вместе с переходом в CAPTURING. */
public record CapturePromptResponse(
    UUID promptId,
    CapturePromptPhase phase,
    CaptureAction action,
    Instant issuedAt
) {
}
