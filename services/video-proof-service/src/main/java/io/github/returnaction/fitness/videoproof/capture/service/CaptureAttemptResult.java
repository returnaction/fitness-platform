package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.videoproof.capture.dto.CreateCaptureAttemptResponse;

/** Контроллер отличает создание от повтора одной и той же команды. */
public record CaptureAttemptResult(CreateCaptureAttemptResponse response, boolean created) {
}
