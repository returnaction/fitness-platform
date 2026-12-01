package io.github.returnaction.fitness.challenge.publication.client.catalog;

import java.util.List;

/**
 * Данные каталога, полученные от Exercise Catalog.
 */
public record ExerciseCatalogResponse(List<Category> categories) {
    /**
     * Копирует список категорий, чтобы состав полученного каталога больше не менялся.
     */
    public ExerciseCatalogResponse {
        categories = List.copyOf(categories);
    }

    /**
     * Раздел каталога со списком упражнений, например упражнения одной группы.
     */
    public record Category(Short id,
                           String code,
                           String name,
                           List<Exercise> exercises) {
        /**
         * Сохраняет неизменяемую копию списка упражнений категории.
         */
        public Category {
            exercises = List.copyOf(exercises);
        }
    }

    /**
     * Упражнение из Catalog с метрикой и перечнем вариантов выполнения.
     */
    public record Exercise(Short id,
                           String code,
                           String name,
                           String description,
                           String metric,
                           Short defaultVariationId,
                           List<Variation> variations) {
        /**
         * Сохраняет неизменяемую копию списка вариантов упражнения.
         */
        public Exercise {
            variations = List.copyOf(variations);
        }
    }

    /**
     * Конкретный вариант упражнения с инструкцией, допустимым диапазоном цели и шагом её изменения.
     */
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
