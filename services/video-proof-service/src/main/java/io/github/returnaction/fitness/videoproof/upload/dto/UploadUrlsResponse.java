package io.github.returnaction.fitness.videoproof.upload.dto;

import io.github.returnaction.fitness.videoproof.upload.storage.SignedUpload;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Условия PUT только для неподтверждённых частей и отдельный список уже принятых номеров. */
public record UploadUrlsResponse(
    UUID submissionId,
    Instant uploadDeadlineAt,
    List<SignedUpload> uploads,
    List<Integer> alreadyConfirmedPartNumbers
) {
    /** Фиксирует состав проверенной партии. */
    public UploadUrlsResponse {
        uploads = List.copyOf(uploads);
        alreadyConfirmedPartNumbers = List.copyOf(alreadyConfirmedPartNumbers);
    }
}
