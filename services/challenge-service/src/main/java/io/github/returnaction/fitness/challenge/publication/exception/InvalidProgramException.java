package io.github.returnaction.fitness.challenge.publication.exception;

import org.springframework.validation.FieldError;

import java.util.List;

/**
 * Переносит найденные ошибки программы в HTTP-обработчик, чтобы автор мог увидеть, какие поля исправить.
 */
public class InvalidProgramException extends RuntimeException {
    private final List<FieldError> errors;

    /**
     * Сохраняет копию списка ошибок, собранных при проверке программы.
     */
    public InvalidProgramException(List<FieldError> errors) {
        this.errors = List.copyOf(errors);
    }

    /**
     * Создаёт ошибку для одного поля, например когда выбранной вариации упражнения нет в Catalog.
     */
    public InvalidProgramException(String field, String code) {
        this(List.of(new FieldError("program", field, null, false, new String[]{code}, null, null)));
    }

    /**
     * Возвращает ошибки с путями полей для формирования ответа HTTP 422.
     */
    public List<FieldError> getErrors() {
        return errors;
    }
}
