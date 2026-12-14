package io.github.returnaction.fitness.challenge.proof.repository.projection;

import io.github.returnaction.fitness.challenge.access.repository.projection.TaskAccessRow;
import java.util.UUID;

/** Участие, день и опубликованные условия для выдачи или восстановления разрешения. */
public interface ProofTaskContext extends TaskAccessRow {

    UUID getParticipantId();
    UUID getTaskId();
    short getDayNumber();
    String getExerciseSnapshot();
    String getTargetSnapshot();
}
