package io.github.returnaction.fitness.challenge.discovery.dto;

import java.util.List;
import java.util.UUID;

public record MyChallengePageResponse(List<JoinedChallenge> items, UUID nextCursor) {

    public MyChallengePageResponse {
        items = List.copyOf(items);
    }
}
