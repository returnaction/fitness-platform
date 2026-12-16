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
            UUID submission = uuid(event.getCorrelationId());
            if ("video.ready".equals(event.getEventType()) && event.getData().hasVideoReady()) {
                VideoReady ready = event.getData().getVideoReady();
                if (ready.getAssetGeneration() == 1 && submission.equals(uuid(ready.getSubmissionId()))) {
                    return Optional.of(new VideoFact(
                        submission,
                        uuid(ready.getAuthorizationId()),
                        uuid(ready.getTaskId()),
                        uuid(ready.getAssetId())
                    ));
                }
            } else if ("video.upload_failed".equals(event.getEventType()) && event.getData().hasVideoUploadFailed()) {
                VideoUploadFailed failure = event.getData().getVideoUploadFailed();
                if (failure.getFailureCode() == UploadFailureCode.UPLOAD_DEADLINE_PASSED
                    && submission.equals(uuid(failure.getSubmissionId()))) {
                    return Optional.of(new VideoFact(
                        submission,
                        uuid(failure.getAuthorizationId()),
                        uuid(failure.getTaskId()),
                        null
                    ));
                }
            }
        } catch (IllegalArgumentException invalidId) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** Исключает сокращённые формы UUID, которые JDK может дополнить нулями до чужого ID. */
    public static UUID uuid(String value) {
        UUID id = UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) {
            throw new IllegalArgumentException("Invalid UUID");
        }
        return id;
    }
}
