package io.github.returnaction.fitness.videoproof.preparation.exception;

/** Challenge одинаково отвечает для чужого и отсутствующего задания. */
public class TaskNotFoundException extends RuntimeException {

    public TaskNotFoundException(Throwable cause) {
        super("Задание не найдено", cause);
    }
}
