package io.github.returnaction.fitness.challenge.publication.snapshot;

import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;

import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidTaskField;
import org.springframework.stereotype.Component;

/**
 * Проверяет задания по каталогу и подготавливает их снимки.
 */
@Component
public class TaskSnapshotFactory {

    /**
     * Готовит данные одного задания для хранения в челлендже.
     *
     * <ol>
     *   <li>Находит в каталоге выбранное упражнение и его вариант.</li>
     *   <li>Сверяет метрику, диапазон и шаг цели, проверяет наличие названий, описания и инструкции.</li>
     *   <li>Собирает снимок упражнения с текстом и целью в повторах или секундах.</li>
     * </ol>
     */
    public TaskSnapshot create(ExerciseCatalogResponse catalog,
                               Short exerciseId,
                               Short variationId,
                               String requestedMetric,
                               long targetValue) {

        ExerciseCatalogResponse.Exercise exercise = findExercise(catalog, exerciseId);
        ExerciseCatalogResponse.Variation variation = findVariation(exercise, variationId);

        String unit = resolveUnit(exercise, requestedMetric);
        validateTarget(variation, targetValue);
        validateSnapshotText(exercise, variation);

        TaskSnapshot.Target target = new TaskSnapshot.Target(exercise.metric(), targetValue, unit);

        return new TaskSnapshot(
            1,
            exercise.id(),
            variation.id(),
            exercise.name(),
            variation.name(),
            variation.description(),
            variation.instructions(),
            target
        );
    }

    /**
     * Ищет выбранное упражнение в полученном каталоге.
     */
    public ExerciseCatalogResponse.Exercise findExercise(ExerciseCatalogResponse catalog, Short exerciseId) {

        return catalog.categories().stream()
            .flatMap(category -> category.exercises().stream())
            .filter(exercise -> exercise.id().equals(exerciseId))
            .findFirst()
            .orElseThrow(() -> new InvalidTaskField("exerciseId", "invalid_value"));
    }

    /**
     * Ищет выбранный вариант внутри упражнения.
     */
    public ExerciseCatalogResponse.Variation findVariation(ExerciseCatalogResponse.Exercise exercise,
                                                           Short variationId) {

        return exercise.variations().stream()
            .filter(variation -> variation.id().equals(variationId))
            .findFirst()
            .orElseThrow(() -> new InvalidTaskField("variationId", "invalid_value"));
    }

    /**
     * Проверяет цель по пределам и шагу выбранного варианта.
     */
    public void validateTarget(ExerciseCatalogResponse.Variation variation, long targetValue) {
        if (targetValue <= 0
            || targetValue < variation.minTarget()
            || targetValue > variation.maxTarget()) {
            throw new InvalidTaskField("targetValue", "out_of_range");
        }

        if (variation.targetStep() <= 0) {
            throw new IllegalArgumentException("Invalid target step in catalog");
        }

        if (targetValue % variation.targetStep() != 0) {
            throw new InvalidTaskField("targetValue", "out_of_range");
        }
    }

    /**
     * Проверяет метрику задания и определяет единицу измерения.
     */
    public String resolveUnit(ExerciseCatalogResponse.Exercise exercise, String requestedMetric) {
        if (exercise.metric() == null || !exercise.metric().equals(requestedMetric)) {
            throw new InvalidTaskField("metric", "invalid_value");
        }

        return switch (exercise.metric()) {
            case "REPETITIONS" -> "REP";
            case "DURATION" -> "SECOND";
            default -> throw new InvalidTaskField("metric", "invalid_value");
        };
    }

    /**
     * Проверяет, что Catalog вернул текст для снимка.
     */
    private void validateSnapshotText(ExerciseCatalogResponse.Exercise exercise,
                                      ExerciseCatalogResponse.Variation variation) {

        if (exercise.name() == null || exercise.name().isBlank()
            || variation.name() == null || variation.name().isBlank()
            || variation.description() == null || variation.description().isBlank()
            || variation.instructions() == null || variation.instructions().isBlank()) {
            throw new IllegalStateException("Catalog returned incomplete task data");
        }
    }
}
