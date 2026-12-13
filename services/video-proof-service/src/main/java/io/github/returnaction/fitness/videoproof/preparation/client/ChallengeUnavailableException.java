package io.github.returnaction.fitness.videoproof.preparation.client;

/** Решение Challenge неизвестно из-за сбоя вызова или нарушения контракта ответа. */
public class ChallengeUnavailableException extends RuntimeException {

    public ChallengeUnavailableException() {
    }

    public ChallengeUnavailableException(Throwable cause) {
        super(cause);
    }
}
