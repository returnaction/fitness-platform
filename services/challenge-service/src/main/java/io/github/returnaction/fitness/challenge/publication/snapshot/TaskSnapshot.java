package io.github.returnaction.fitness.challenge.publication.snapshot;

/**
 * Проверенные данные одного задания на момент публикации.
 */
public record TaskSnapshot(int schemaVersion,
                           Short exerciseId,
                           Short variationId,
                           String exerciseName,
                           String variationName,
                           String description,
                           String instructions,
                           Target target) {
    /**
     * Цель задания и её единица измерения.
     */
    public record Target(String metric, long value, String unit) {
    }
}
