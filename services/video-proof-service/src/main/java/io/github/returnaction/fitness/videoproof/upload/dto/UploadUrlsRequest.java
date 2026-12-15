package io.github.returnaction.fitness.videoproof.upload.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureCommitmentRequest.Int32;
import java.util.List;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Номера частей в исходном подписанном запросе, включая −1 для init. */
public record UploadUrlsRequest(
    @JsonSetter(contentNulls = Nulls.FAIL) @JsonDeserialize(contentUsing = Int32.class) List<Integer> partNumbers
) {
    /** Отсутствие номеров обрабатывается так же, как пустая партия. */
    public UploadUrlsRequest {
        partNumbers = partNumbers == null ? List.of() : List.copyOf(partNumbers);
    }
}
