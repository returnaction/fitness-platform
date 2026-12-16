package io.github.returnaction.fitness.moderation.review.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Частичная оценка. Отсутствие значения передаётся явно через null. */
public record Assessment(@JsonProperty(required = true) Integer exerciseId,
                         @JsonProperty(required = true) Integer variationId,
                         @JsonProperty(required = true) Long value,
                         @JsonProperty(required = true) String unit,
                         @JsonProperty(required = true) String technique) {
}
