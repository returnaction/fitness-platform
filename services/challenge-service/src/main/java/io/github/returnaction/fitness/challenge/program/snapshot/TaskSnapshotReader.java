package io.github.returnaction.fitness.challenge.program.snapshot;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Восстанавливает снимок задания v1 из опубликованного упражнения и отдельной цели. */
@Component
@RequiredArgsConstructor
public class TaskSnapshotReader {

    private final ObjectMapper objectMapper;

    /** Берёт опубликованные условия Challenge и отдельную числовую цель без сведений об игроке. */
    public TaskSnapshot read(String exerciseSnapshot, String targetSnapshot) {
        TaskSnapshot exercise = objectMapper.readValue(exerciseSnapshot, TaskSnapshot.class);
        TaskSnapshot.Target target = objectMapper.readValue(targetSnapshot, TaskSnapshot.Target.class);
        return new TaskSnapshot(
            1,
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
