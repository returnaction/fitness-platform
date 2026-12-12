package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.PublishedTask;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Читает опубликованное задание для карточки и My Tasks из двух JSON-снимков. */
@Component
@RequiredArgsConstructor
public class PublishedTaskReader {

    private final ObjectMapper objectMapper;

    /** Читает инструкцию и цель, сохранённые при публикации. */
    public PublishedTask read(ChallengeTaskEntity task) {
        TaskSnapshot exercise = objectMapper.readValue(task.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = objectMapper.readValue(task.getTargetSnapshot(), TaskSnapshot.Target.class);

        return new PublishedTask(
            task.getId(),
            task.getPosition(),
            exercise.exerciseId(),
            exercise.variationId(),
            exercise.exerciseName(),
            exercise.variationName(),
            exercise.description(),
            exercise.instructions(),
            target
        );
    }
}
