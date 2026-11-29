package io.github.returnaction.fitness.challenge.publication.catalog;

import java.util.List;

/**
 * Данные каталога, полученные от Exercise Catalog.
 */
public record ExerciseCatalogResponse(List<Category> categories) {

    public record Category(Short id,
                           String code,
                           String name,
                           List<Exercise> exercises) {
    }

    public record Exercise(Short id,
                           String code,
                           String name,
                           String description,
                           String metric,
                           Short defaultVariationId,
                           List<Variation> variations) {
    }

    public record Variation(Short id,
                            String code,
                            String name,
                            String description,
                            String instructions,
                            long minTarget,
                            long maxTarget,
                            long targetStep) {
    }
}
