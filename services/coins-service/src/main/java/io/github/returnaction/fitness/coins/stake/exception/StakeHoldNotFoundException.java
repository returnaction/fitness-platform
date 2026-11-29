package io.github.returnaction.fitness.coins.stake.exception;

public class StakeHoldNotFoundException extends RuntimeException {
    public StakeHoldNotFoundException() {
        super("Stake hold not found");
    }
}
