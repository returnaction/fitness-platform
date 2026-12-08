package io.github.returnaction.fitness.challenge.discovery.exception;

/** Безопасный код причины временной недоступности всей карточки. */
public class DetailUnavailableException extends RuntimeException {
    public DetailUnavailableException(String code) {
        super(code);
    }
}
