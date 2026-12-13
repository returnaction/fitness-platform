package io.github.returnaction.fitness.videoproof.preparation.exception;

/** Различает причины, по которым игрок не может перейти к выполнению задания. */
public class TaskPreparationConflictException extends RuntimeException {

    private final String code;

    /** Сохраняет код отказа и безопасное пояснение для игрока. */
    public TaskPreparationConflictException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
