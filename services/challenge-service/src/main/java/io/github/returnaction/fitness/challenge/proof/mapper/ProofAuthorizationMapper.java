package io.github.returnaction.fitness.challenge.proof.mapper;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshotReader;
import io.github.returnaction.fitness.challenge.proof.dto.ProofAuthorizationResult;
import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.repository.projection.ProofTaskContext;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskTarget;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Восстанавливает ответ v1 из сохранённых сроков и условий публикации. */
@Component
@RequiredArgsConstructor
public class ProofAuthorizationMapper {

    private final TaskSnapshotReader taskSnapshotReader;

    /** Использует один формат при первой выдаче и повторе, независимо от версии JSON упражнения. */
    public ProofAuthorizationResult authorized(ProofTaskContext task, ChallengeProofAuthorizationEntity authorization) {
        ProofUploadAuthorization proof = ProofUploadAuthorization.newBuilder()
            .setAuthorizationId(authorization.getId().toString())
            .setSubmissionId(authorization.getSubmissionId().toString())
            .setChallengeId(task.getChallengeId().toString())
            .setParticipantId(authorization.getParticipantId().toString())
            .setTaskId(authorization.getTaskId().toString())
            .setUploadStartedAt(timestamp(authorization.getUploadStartedAt()))
            .setTaskDeadlineAt(timestamp(authorization.getTaskDeadlineAt()))
            .setUploadDeadlineAt(timestamp(authorization.getUploadDeadlineAt()))
            .setTaskSnapshotVersion(1)
            .setTaskSnapshot(snapshot(task))
            .build();
        return ProofAuthorizationResult.authorized(proof);
    }

    /** Берёт цель из отдельного снимка, как при чтении личных заданий. */
    private ProofTaskSnapshot snapshot(ProofTaskContext task) {
        TaskSnapshot exercise = taskSnapshotReader.read(task.getExerciseSnapshot(), task.getTargetSnapshot());
        TaskSnapshot.Target target = exercise.target();
        return ProofTaskSnapshot.newBuilder()
            .setDayNumber(task.getDayNumber())
            .setExerciseId(exercise.exerciseId())
            .setVariationId(exercise.variationId())
            .setExerciseName(exercise.exerciseName())
            .setVariationName(exercise.variationName())
            .setDescription(exercise.description())
            .setInstructions(exercise.instructions())
            .setTarget(ProofTaskTarget.newBuilder()
                .setMetric(target.metric())
                .setValue(target.value())
                .setUnit(target.unit()))
            .build();
    }

    /** Передаёт срок без потери точности PostgreSQL. */
    private Timestamp timestamp(Instant instant) {
        return Timestamp.newBuilder().setSeconds(instant.getEpochSecond()).setNanos(instant.getNano()).build();
    }
}
