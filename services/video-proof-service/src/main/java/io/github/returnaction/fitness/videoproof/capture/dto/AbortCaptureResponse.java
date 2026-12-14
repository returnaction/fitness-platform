package io.github.returnaction.fitness.videoproof.capture.dto;

import io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState;
import java.time.Instant;
import java.util.UUID;

/** У отмены нет причины и времени фиксации, у ошибки sealedAt обязательно даже при null. */
public sealed interface AbortCaptureResponse {
    record Aborted(UUID attemptId, CaptureAttemptState state, Instant finishedAt, Instant serverTime)
        implements AbortCaptureResponse {
    }

    record Failed(UUID attemptId, CaptureAttemptState state, Instant finishedAt, Instant serverTime,
                  String failureCode, Instant sealedAt) implements AbortCaptureResponse {
    }
}
