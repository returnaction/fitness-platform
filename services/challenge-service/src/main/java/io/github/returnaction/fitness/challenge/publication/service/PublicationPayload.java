package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.snapshot.TaskSnapshot;
import java.util.List;

/**
 * Программа и снимки заданий, которые останутся в заявке после перезапуска. При финализации сервис читает
 * упражнения отсюда, даже если Catalog уже недоступен.
 */
public record PublicationPayload(int schemaVersion, CreateChallengeRequest program, List<List<TaskSnapshot>> snapshots) {
    /**
     * Копирует списки снимков по дням и проверяет версию формата, по которой сервис умеет восстановить
     * программу.
     */
    public PublicationPayload {
        snapshots = List.copyOf(snapshots.stream().map(List::copyOf).toList());
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported publication payload version");
        }
    }
}
