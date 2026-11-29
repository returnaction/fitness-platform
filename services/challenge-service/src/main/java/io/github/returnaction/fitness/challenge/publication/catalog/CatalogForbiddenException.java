package io.github.returnaction.fitness.challenge.publication.catalog;

/** Catalog отказал в доступе к данным. */
public class CatalogForbiddenException extends RuntimeException {

    public CatalogForbiddenException() {
        super("Exercise Catalog access denied");
    }
}
