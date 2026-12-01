package io.github.returnaction.fitness.challenge.publication.exception;

/**
 * Означает, что получить каталог для публикации сейчас не удалось. HTTP-обработчик сообщает автору о
 * временной недоступности.
 */
public class CatalogUnavailableException extends RuntimeException {
    /**
     * Создаёт ошибку недоступности Catalog без данных запроса автора.
     */
    public CatalogUnavailableException() {
        super("Exercise catalog is unavailable");
    }
}
