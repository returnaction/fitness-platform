package io.github.returnaction.fitness.moderation.review.dto;

import java.util.UUID;

/** Подтверждение записи в Moderation до применения в Challenge. */
public record DecisionReceipt(UUID decisionId, UUID caseId, String verdict, String caseState, String decisionStatus) {
}
