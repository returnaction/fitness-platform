package io.github.returnaction.fitness.videoproof.capture.entity;

/** Состояние попытки, включая передачу уже зафиксированной записи. */
public enum CaptureAttemptState {
    AUTHORIZED, CAPTURING, SEALED, UPLOAD_STARTED, COMPLETED, ABORTED, FAILED
}
