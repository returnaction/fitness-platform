package io.github.returnaction.fitness.challenge.proof.mapper;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.repository.projection.ProofTaskContext;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskTarget;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Восстанавливает ответ v1 из сохранённых сроков и условий публикации. */
@Component
@RequiredArgsConstructor
public class ProofAuthorizationMapper {

    private final ObjectMapper objectMapper;

    /** Использует один формат при первой выдаче и повторе, независимо от версии JSON упражнения. */
    public BeginProofUploadResponse authorized(ProofTaskContext task, ChallengeProofAuthorizationEntity authorization) {
        return BeginProofUploadResponse.newBuilder()
            .setOperationId(authorization.getOperationId().toString())
            .setOutcome(BeginProofUploadOutcome.AUTHORIZED)
            .setAuthorization(ProofUploadAuthorization.newBuilder()
                .setAuthorizationId(authorization.getId().toString())
                .setSubmissionId(authorization.getSubmissionId().toString())
                .setChallengeId(task.getChallengeId().toString())
                .setParticipantId(authorization.getParticipantId().toString())
                .setTaskId(authorization.getTaskId().toString())
                .setUploadStartedAt(timestamp(authorization.getUploadStartedAt()))
                .setTaskDeadlineAt(timestamp(authorization.getTaskDeadlineAt()))
                .setUploadDeadlineAt(timestamp(authorization.getUploadDeadlineAt()))
                .setTaskSnapshotVersion(1)
                .setTaskSnapshot(snapshot(task)))
            .build();
    }

    /** Берёт цель из отдельного снимка, как при чтении личных заданий. */
    private ProofTaskSnapshot snapshot(ProofTaskContext task) {
        TaskSnapshot exercise = objectMapper.readValue(task.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = objectMapper.readValue(task.getTargetSnapshot(), TaskSnapshot.Target.class);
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
