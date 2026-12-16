package io.github.returnaction.fitness.challenge.review.dto;

import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.UploadFailureCode;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReady;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoUploadFailed;
import java.util.Optional;
import java.util.UUID;

/** Проверенный факт Video Proof. Только у доказанного опоздания нет идентификатора файла. */
public record VideoFact(UUID submissionId, UUID authorizationId, UUID taskId, UUID assetId) {

    /** Проверяет оболочку и соответствующий ей вариант данных контракта v1. */
    public static Optional<VideoFact> read(ReviewEvent event) {
        if (!"video-proof".equals(event.getProducer()) || event.getSchemaVersion() != 1
            || !event.hasOccurredAt() || !Timestamps.isValid(event.getOccurredAt())) {
            return Optional.empty();
        }
        try {
            UUID submission = UUID.fromString(event.getCorrelationId());
            if ("video.ready".equals(event.getEventType()) && event.getData().hasVideoReady()) {
                VideoReady ready = event.getData().getVideoReady();
                if (ready.getAssetGeneration() == 1 && submission.equals(UUID.fromString(ready.getSubmissionId()))) {
                    return Optional.of(new VideoFact(
                        submission,
                        UUID.fromString(ready.getAuthorizationId()),
                        UUID.fromString(ready.getTaskId()),
                        UUID.fromString(ready.getAssetId())
                    ));
                }
            } else if ("video.upload_failed".equals(event.getEventType()) && event.getData().hasVideoUploadFailed()) {
                VideoUploadFailed failure = event.getData().getVideoUploadFailed();
                if (failure.getFailureCode() == UploadFailureCode.UPLOAD_DEADLINE_PASSED
                    && submission.equals(UUID.fromString(failure.getSubmissionId()))) {
                    return Optional.of(new VideoFact(
                        submission,
                        UUID.fromString(failure.getAuthorizationId()),
                        UUID.fromString(failure.getTaskId()),
                        null
                    ));
                }
            }
        } catch (IllegalArgumentException invalidId) {
            return Optional.empty();
        }
        return Optional.empty();
    }
}
