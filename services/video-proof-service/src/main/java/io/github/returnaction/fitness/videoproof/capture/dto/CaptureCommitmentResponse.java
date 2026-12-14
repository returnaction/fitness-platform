package io.github.returnaction.fitness.videoproof.capture.dto;

import java.time.Instant;
import java.util.UUID;

/** При повторе меняется только serverTime, свежесть определяет первое receivedAt. */
public record CaptureCommitmentResponse(UUID attemptId, int partNumber, Instant receivedAt, Instant serverTime) {
}
