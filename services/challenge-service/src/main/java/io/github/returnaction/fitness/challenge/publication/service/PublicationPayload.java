package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import java.util.ArrayList;
import java.util.Collections;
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
        var days = new ArrayList<>(snapshots);
        days.replaceAll(List::copyOf);
        snapshots = Collections.unmodifiableList(days);
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported publication payload version");
        }
    }
}
