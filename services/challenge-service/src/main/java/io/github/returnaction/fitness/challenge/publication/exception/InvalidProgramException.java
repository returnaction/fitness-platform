package io.github.returnaction.fitness.challenge.publication.exception;

import org.springframework.validation.FieldError;

import java.util.List;

public class InvalidProgramException extends RuntimeException {
    private final List<FieldError> errors;

    public InvalidProgramException(List<FieldError> errors) {
        this.errors = List.copyOf(errors);
    }

    public InvalidProgramException(String field, String code) {
        this(List.of(new FieldError("program", field, null, false, new String[]{code}, null, null)));
    }

    public List<FieldError> getErrors() {
        return errors;
    }
}
