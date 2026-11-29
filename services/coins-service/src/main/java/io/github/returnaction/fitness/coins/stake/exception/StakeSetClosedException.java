package io.github.returnaction.fitness.coins.stake.exception;

public class StakeSetClosedException extends RuntimeException {
    public StakeSetClosedException() {
        super("Stake set is closed for new reservations");
    }
}
