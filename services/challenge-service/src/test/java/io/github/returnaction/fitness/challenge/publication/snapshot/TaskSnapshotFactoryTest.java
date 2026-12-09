package io.github.returnaction.fitness.challenge.publication.snapshot;

import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;

import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse.Category;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse.Exercise;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse.Variation;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidTaskField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class TaskSnapshotFactoryTest {

    private final TaskSnapshotFactory factory = new TaskSnapshotFactory();
    private final Variation squat = new Variation((short) 11, "classic", "Classic squat",
        "Squat description", "Bend your knees", 2, 20, 2);
    private final Variation plank = new Variation((short) 22, "forearm", "Forearm plank",
        "Plank description", "Hold still", 12, 60, 5);
    private final ExerciseCatalogResponse catalog = catalog(
        exercise((short) 1, "Squat", "REPETITIONS", squat),
        exercise((short) 2, "Plank", "DURATION", plank));

    @Test
    void createsRepetitionsSnapshotFromSelectedVariation() {
        TaskSnapshot snapshot = factory.create(catalog, (short) 1, squat.id(), "REPETITIONS", 10);

        assertThat(snapshot).isEqualTo(new TaskSnapshot(1, (short) 1, (short) 11,
            "Squat", "Classic squat", "Squat description", "Bend your knees",
            new TaskSnapshot.Target("REPETITIONS", 10, "REP")));
    }

    @ParameterizedTest
    @ValueSource(longs = {15, 60})
    void usesSecondsForDurationAndCountsStepsFromZero(long seconds) {
        TaskSnapshot snapshot = factory.create(catalog, (short) 2, plank.id(), "DURATION", seconds);

        assertThat(snapshot.target()).isEqualTo(new TaskSnapshot.Target("DURATION", seconds, "SECOND"));
    }

    @ParameterizedTest
    @ValueSource(longs = {2, 20})
    void acceptsInclusiveRepetitionLimits(long repetitions) {
        TaskSnapshot snapshot = factory.create(catalog, (short) 1, squat.id(), "REPETITIONS", repetitions);

        assertThat(snapshot.target().value()).isEqualTo(repetitions);
    }

    @ParameterizedTest
    @CsvSource({
        "99, 11, REPETITIONS, 10",
        "1, 22, REPETITIONS, 10",
        "1, 11, DURATION, 10",
        "1, 11, REPETITIONS, 0",
        "1, 11, REPETITIONS, 22",
        "1, 11, REPETITIONS, 9",
        "2, 22, DURATION, 10",
        "2, 22, DURATION, 17"
    })
    void rejectsInvalidTask(short exerciseId, short variationId, String metric, long value) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory.create(catalog, exerciseId, variationId, metric, value));
    }

    @Test
    void reportsMissingCatalogMetricAtTaskField() {
        ExerciseCatalogResponse missing = catalog(exercise((short) 1, "Squat", null, squat));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            factory.create(missing, (short) 1, squat.id(), "REPETITIONS", 10))
            .isInstanceOfSatisfying(InvalidTaskField.class, ex -> assertThat(ex.getField()).isEqualTo("metric"));
    }

    @Test
    void rejectsUnsupportedCatalogMetric() {
        ExerciseCatalogResponse unsupported = catalog(exercise((short) 1, "Squat", "WEIGHT", squat));

        assertThatIllegalArgumentException()
            .isThrownBy(() -> factory.create(unsupported, (short) 1, squat.id(), "WEIGHT", 10));
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NULL, Classic, Description, Instructions",
        "Squat, '', Description, Instructions",
        "Squat, Classic, ' ', Instructions",
        "Squat, Classic, Description, NULL"
    }, nullValues = "NULL")
    void rejectsIncompleteSnapshotText(String exerciseName, String variationName,
                                       String description, String instructions) {
        Variation variation = new Variation(squat.id(), squat.code(), variationName,
            description, instructions, 2, 20, 2);
        ExerciseCatalogResponse incomplete = catalog(exercise((short) 1, exerciseName, "REPETITIONS", variation));

        assertThatIllegalStateException()
            .isThrownBy(() -> factory.create(incomplete, (short) 1, variation.id(), "REPETITIONS", 10));
    }

    private static Exercise exercise(short id, String name, String metric, Variation variation) {
        return new Exercise(id, "exercise-" + id, name, "Exercise description",
            metric, variation.id(), List.of(variation));
    }

    private static ExerciseCatalogResponse catalog(Exercise... exercises) {
        return new ExerciseCatalogResponse(List.of(new Category((short) 1, "strength", "Strength", List.of(exercises))));
    }
}
