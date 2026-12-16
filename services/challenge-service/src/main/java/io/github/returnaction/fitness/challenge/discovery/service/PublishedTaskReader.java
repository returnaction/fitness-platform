package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.PublishedTask;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshotReader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Читает опубликованное задание для карточки и My Tasks из двух JSON-снимков. */
@Component
@RequiredArgsConstructor
public class PublishedTaskReader {

    private final TaskSnapshotReader taskSnapshotReader;

    /** Читает инструкцию и цель, сохранённые при публикации. */
    public PublishedTask read(ChallengeTaskEntity task) {
        TaskSnapshot exercise = taskSnapshotReader.read(task.getExerciseSnapshot(), task.getTargetSnapshot());

        return new PublishedTask(
            task.getId(),
            task.getPosition(),
            exercise.exerciseId(),
            exercise.variationId(),
            exercise.exerciseName(),
            exercise.variationName(),
            exercise.description(),
            exercise.instructions(),
            exercise.target()
        );
    }
}
