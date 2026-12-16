package io.github.returnaction.fitness.moderation.admission.dto;

import com.google.protobuf.util.Timestamps;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ProofReviewAdmissionRevoked;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ProofReviewAdmitted;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskSnapshot;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskTarget;
import java.util.Optional;
import java.util.UUID;

/** Проверенная версия допуска. У отзыва нет файла и снимка. */
@SuppressFBWarnings(value = "EI_EXPOSE_REP",
    justification = "ReviewEvent и ReviewTaskSnapshot являются неизменяемыми сообщениями Protobuf, не Builder.")
public record Admission(ReviewEvent event, UUID submissionId, UUID admissionId, UUID taskId, long version,
                        UUID assetId, ReviewTaskSnapshot task) {

    /** Проверяет конверт v1 и согласованность типа события, привязок и данных Challenge. */
    public static Optional<Admission> read(ReviewEvent event) {
        if (!"challenge".equals(event.getProducer()) || event.getSchemaVersion() != 1
            || !event.hasOccurredAt() || !Timestamps.isValid(event.getOccurredAt())) {
            return Optional.empty();
        }
        try {
            UUID submission = uuid(event.getCorrelationId());
            if ("proof.review_admitted".equals(event.getEventType()) && event.getData().hasProofReviewAdmitted()) {
                ProofReviewAdmitted admitted = event.getData().getProofReviewAdmitted();
                if (submission.equals(uuid(admitted.getSubmissionId())) && admitted.getAdmissionVersion() > 0
                    && admitted.getAssetGeneration() == 1 && validSnapshot(admitted.getTaskSnapshot())) {
                    return Optional.of(new Admission(
                        event,
                        submission,
                        uuid(admitted.getAdmissionId()),
                        uuid(admitted.getTaskId()),
                        admitted.getAdmissionVersion(),
                        uuid(admitted.getAssetId()),
                        admitted.getTaskSnapshot()
                    ));
                }
            } else if ("proof.review_admission_revoked".equals(event.getEventType())
                && event.getData().hasProofReviewAdmissionRevoked()) {
                ProofReviewAdmissionRevoked revoked = event.getData().getProofReviewAdmissionRevoked();
                if (submission.equals(uuid(revoked.getSubmissionId())) && revoked.getAdmissionVersion() > 0
                    && revoked.hasRevokedAt() && Timestamps.isValid(revoked.getRevokedAt())
                    && !revoked.getReasonCode().isBlank()) {
                    return Optional.of(new Admission(
                        event,
                        submission,
                        uuid(revoked.getAdmissionId()),
                        uuid(revoked.getTaskId()),
                        revoked.getAdmissionVersion(),
                        null,
                        null
                    ));
                }
            }
        } catch (IllegalArgumentException invalidId) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** Не принимает сокращённую запись UUID, которую JDK дополняет ведущими нулями. */
    public static UUID uuid(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equalsIgnoreCase(text)) {
            throw new IllegalArgumentException("Invalid UUID");
        }
        return id;
    }

    /** Проверяет снимок источника до записи в очередь, включая единицу измерения цели. */
    private static boolean validSnapshot(ReviewTaskSnapshot task) {
        ReviewTaskTarget target = task.getTarget();
        if (task.getSchemaVersion() != 1 || task.getExerciseId() < 1 || task.getExerciseId() > Short.MAX_VALUE
            || task.getVariationId() < 1 || task.getVariationId() > Short.MAX_VALUE
            || task.getExerciseName().isBlank() || task.getVariationName().isBlank()
            || task.getDescription().isBlank() || task.getInstructions().isBlank() || target.getValue() <= 0) {
            return false;
        }
        return switch (target.getMetric()) {
            case REPETITIONS -> target.getUnit() == ReviewTaskTarget.Unit.REP;
            case DURATION -> target.getUnit() == ReviewTaskTarget.Unit.SECOND && !supported(task);
            default -> false;
        };
    }

    /** Только обычные отжимания из исходного каталога передаются на подсчёт. */
    public static boolean supported(ReviewTaskSnapshot task) {
        return task.getExerciseId() == 2 && task.getVariationId() == 2;
    }

    /** Состояние для guard, в том числе если отзыв пришёл первым. */
    public String state() {
        return assetId == null ? "REVOKED" : "ADMITTED";
    }
}
