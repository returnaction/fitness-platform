package io.github.returnaction.fitness.moderation.review.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Страница открытых дел без файлов и личных данных. */
public record ReviewPage(List<Item> items, String nextCursor) {
    /** Фиксирует порядок страницы. */
    public ReviewPage {
        items = List.copyOf(items);
    }

    /** Цель и названия из снимка Challenge. */
    public record Item(UUID caseId, String state, long version, String aiStatus, Instant createdAt,
                       String exerciseName, String variationName, JsonNode target) {
    }
}
