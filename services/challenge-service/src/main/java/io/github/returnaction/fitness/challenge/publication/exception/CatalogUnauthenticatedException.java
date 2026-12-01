package io.github.returnaction.fitness.challenge.publication.exception;

/** Catalog не принял авторизацию запроса. */
public class CatalogUnauthenticatedException extends RuntimeException {

    /**
     * Создаёт ошибку для случая, когда Catalog отклонил токен автора.
     */
    public CatalogUnauthenticatedException() {
        super("Exercise Catalog authentication failed");
    }
}
