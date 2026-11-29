package io.github.returnaction.fitness.coins.stake.exception;

public class StakeOperationConflictException extends RuntimeException{
    public StakeOperationConflictException(){
        super("Stake operation ID was reused with different parameters");
    }
}
