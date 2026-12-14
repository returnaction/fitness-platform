package io.github.returnaction.fitness.videoproof.capture.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Указывает первый отсутствующий номер для повторной отправки с устройства. */
@Getter
@RequiredArgsConstructor
public class UnexpectedPartNumberException extends RuntimeException {
    private final int expectedPartNumber;
}
