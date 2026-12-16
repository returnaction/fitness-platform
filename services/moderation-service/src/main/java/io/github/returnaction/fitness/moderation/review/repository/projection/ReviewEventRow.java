package io.github.returnaction.fitness.moderation.review.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Неизменные поля события для повторной доставки без повторной загрузки решения. */
public interface ReviewEventRow {
    UUID getEventId();
    String getEventType();
    int getSchemaVersion();
    UUID getAggregateId();
    String getPayload();
    Instant getCreatedAt();
}
