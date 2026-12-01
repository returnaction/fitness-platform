package io.github.returnaction.fitness.challenge.publication.exception;

/** Catalog отказал в доступе к данным. */
public class CatalogForbiddenException extends RuntimeException {

    /**
     * Создаёт ошибку для случая, когда Catalog запретил автору читать упражнения.
     */
    public CatalogForbiddenException() {
        super("Exercise Catalog access denied");
    }
}
