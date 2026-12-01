package io.github.returnaction.fitness.challenge.publication.controller;

import java.util.UUID;

/** Canonical UUID used in publication headers and operation paths. */
public record PublicationId(UUID value) {
    public static PublicationId valueOf(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException("Expected a canonical UUID");
        }
        return new PublicationId(id);
    }
}
