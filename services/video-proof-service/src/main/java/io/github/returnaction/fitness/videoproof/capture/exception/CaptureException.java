package io.github.returnaction.fitness.videoproof.capture.exception;

/** Публичный код отказа без идентификаторов и данных ключа. */
public class CaptureException extends RuntimeException {
    public CaptureException(String code) {
        super(code);
    }
}
