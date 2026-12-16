package io.github.returnaction.fitness.moderation.review.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** Команда без полей ИИ, пользователя и права на апелляцию. */
public record DecisionRequest(@NotNull @Positive Long caseVersion, @NotNull String verdict,
                              @JsonProperty(required = true) String reason, Assessment observed) {
}
