package io.github.returnaction.fitness.challenge.review.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Неизменные поля исходящего события допуска или отзыва. */
public interface ReviewEventRow {
    UUID getEventId();
    String getEventType();
    int getSchemaVersion();
    UUID getAggregateId();
    String getPayload();
    Instant getCreatedAt();
}
