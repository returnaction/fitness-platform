package io.github.returnaction.fitness.coins.stake.exception;

public class StakeHoldChallengeMismatchException extends RuntimeException {
    public StakeHoldChallengeMismatchException() {
        super("Stake hold belongs to another challenge");
    }
}
