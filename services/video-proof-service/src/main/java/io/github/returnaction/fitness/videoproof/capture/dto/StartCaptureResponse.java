package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** При повторе обновляется только время ответа. */
public record StartCaptureResponse(
    UUID attemptId,
    CaptureAttemptState state,
    Instant startedAt,
    Instant serverTime,
    CapturePromptResponse prompt
) {
}
