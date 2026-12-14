package io.github.returnaction.fitness.videoproof.capture.repository.projection;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAction;
import io.github.returnaction.fitness.videoproof.capture.entity.CapturePromptPhase;
import java.time.Instant;
import java.util.UUID;

/** Данные выданной подсказки для повторного ответа и подтверждения. */
public interface PromptRow {
    UUID getPromptId();
    CapturePromptPhase getPhase();
    CaptureAction getAction();
    Instant getIssuedAt();
    Instant getCompletedAt();
}
