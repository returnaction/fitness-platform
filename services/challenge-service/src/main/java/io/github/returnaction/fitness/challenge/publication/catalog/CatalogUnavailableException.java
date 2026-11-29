package io.github.returnaction.fitness.challenge.publication.catalog;

public class CatalogUnavailableException extends RuntimeException {
    public CatalogUnavailableException() {
        super("Exercise catalog is unavailable");
    }
}
