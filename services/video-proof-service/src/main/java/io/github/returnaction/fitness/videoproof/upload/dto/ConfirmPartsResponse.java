package io.github.returnaction.fitness.videoproof.upload.dto;

import java.util.List;

/** Результаты партии и общий прогресс с учётом init. */
public record ConfirmPartsResponse(String status, int totalParts, int confirmedParts,
                                   long totalBytes, long confirmedBytes, List<Result> results) {
    /** Возвращает неизменный снимок успешной транзакции. */
    public ConfirmPartsResponse {
        results = List.copyOf(results);
    }

    /** Состояние одного запрошенного номера после учёта конкурентных подтверждений. */
    public record Result(int partNumber, String status) {
    }
}
