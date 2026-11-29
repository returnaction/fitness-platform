package io.github.returnaction.fitness.coins.stake.exception;

/**
 * Резерв больше не находится в активном состоянии.
 */
public class StakeHoldNotReleasableException extends RuntimeException {
    public StakeHoldNotReleasableException() {
        super("Stake hold is not releasable");
    }
}
