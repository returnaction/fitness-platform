package io.github.returnaction.fitness.videoproof.processing.service;

/** Допустимые причины остановки фоновой сборки в video_processing_jobs. */
public enum ProcessingError {
    TIMEOUT,
    WORKER_UNAVAILABLE,
    S3_UNAVAILABLE,
    NO_SPACE,
    INTEGRITY_FAILED,
    INVALID_MEDIA,
    RECOVERY_UNCONFIRMED
}
