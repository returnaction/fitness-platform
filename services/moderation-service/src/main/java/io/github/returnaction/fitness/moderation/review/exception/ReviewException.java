package io.github.returnaction.fitness.moderation.review.exception;

/** Стабильный код отказа без содержимого команды. */
public class ReviewException extends RuntimeException {
    /** Передаёт причину отказа обработчику API. */
    public ReviewException(String code) {
        super(code);
    }
}
