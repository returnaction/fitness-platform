package io.github.returnaction.fitness.moderation.review.dto;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Открытая карточка. Ссылка выдаётся отдельно владельцем файла. */
public record ReviewDetail(UUID caseId, String state, long version, Asset asset, JsonNode task,
                           String aiStatus, Assessment ai) {
    /** Точное поколение готового файла. */
    public record Asset(UUID id, int generation) {
    }
}
