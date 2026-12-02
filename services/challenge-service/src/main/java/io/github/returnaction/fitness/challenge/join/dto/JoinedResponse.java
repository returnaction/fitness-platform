package io.github.returnaction.fitness.challenge.join.dto;

import java.util.UUID;

/** Подтверждённое участие игрока без внутренних сведений о резерве. */
public record JoinedResponse(UUID challengeId, String participationStatus) {
    /** Формирует результат вступления по ID челленджа. */
    public static JoinedResponse from(UUID id) {
        return new JoinedResponse(id, "JOINED");
    }
}
