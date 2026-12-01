package io.github.returnaction.fitness.challenge.publication.exception;

import lombok.Getter;
import org.springframework.validation.FieldError;

import java.util.List;

/**
 * Переносит найденные ошибки программы в HTTP-обработчик, чтобы автор мог увидеть, какие поля исправить.
 */
@Getter
public class InvalidProgramException extends RuntimeException {

    /**
     * -- GETTER --
     *  Возвращает ошибки с путями полей для формирования ответа HTTP 422.
     */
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

}
