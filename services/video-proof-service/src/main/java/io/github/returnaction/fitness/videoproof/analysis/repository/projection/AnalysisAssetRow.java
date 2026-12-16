package io.github.returnaction.fitness.videoproof.analysis.repository.projection;

import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import java.util.UUID;

/** Задание для проверки допуска и принятый при сборке MP4. */
public interface AnalysisAssetRow {
    UUID getTaskId();
    String getObjectKey();
    String getObjectVersion();
    long getSizeBytes();
    String getSha256();
    long getDurationMs();

    /** Восстанавливает параметры файла 031 без выдачи адреса хранилища вызывающему сервису. */
    default PlaybackAsset playbackAsset() {
        return new PlaybackAsset(
            getObjectKey(),
            getObjectVersion(),
            getSizeBytes(),
            getSha256(),
            getDurationMs()
        );
    }
}
