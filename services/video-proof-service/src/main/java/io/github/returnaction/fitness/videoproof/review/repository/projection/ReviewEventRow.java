package io.github.returnaction.fitness.videoproof.review.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Неизменные поля события для повторной доставки без чтения видео и передачи. */
public interface ReviewEventRow {
    UUID getEventId();
    String getEventType();
    int getSchemaVersion();
    UUID getAggregateId();
    String getPayload();
    Instant getCreatedAt();
}
