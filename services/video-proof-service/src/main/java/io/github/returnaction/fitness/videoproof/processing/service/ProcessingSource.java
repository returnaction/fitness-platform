package io.github.returnaction.fitness.videoproof.processing.service;

import java.util.List;
import java.util.UUID;

/** Подтверждённая передача и точные версии от init до последнего фрагмента. */
public record ProcessingSource(UUID submissionId, long durationMs, List<Part> parts) {
    /** Сохраняет порядок частей на всё время чтения S3. */
    public ProcessingSource {
        parts = List.copyOf(parts);
    }

    /** Манифест измеряет видео. Звук может продлить MP4 ещё на 200 мс. */
    public boolean acceptsPlaybackDuration(long playbackMs) {
        long differenceMs = playbackMs - durationMs;
        return differenceMs >= -100 && differenceMs <= 200;
    }

    /** Размер и SHA-256 в нижнем шестнадцатеричном регистре взяты из подтверждения 029. */
    public record Part(String objectKey, String objectVersion, long sizeBytes, String sha256) {
        @Override
        public String toString() {
            return "Part[sizeBytes=" + sizeBytes + "]";
        }
    }

    @Override
    public String toString() {
        return "ProcessingSource[parts=" + parts.size() + "]";
    }
}
