package io.github.returnaction.fitness.challenge.publication.exception;

import lombok.Getter;

/**
 * Указывает поле задания, которое не прошло проверку по каталогу. Сервис подготовки добавит к нему номер
 * дня и индекс задания в запросе.
 */
@Getter
public class InvalidTaskField extends IllegalArgumentException {
    private final String field;
    private final String code;

    /**
     * Запоминает имя поля задания и код нарушения для ответа автору.
     */
    public InvalidTaskField(String field, String code) {
        super(field);
        this.field = field;
        this.code = code;
    }
}
