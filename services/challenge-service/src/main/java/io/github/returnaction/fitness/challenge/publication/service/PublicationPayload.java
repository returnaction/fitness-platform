package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.catalog.TaskSnapshot;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import java.util.List;

public record PublicationPayload(int schemaVersion, CreateChallengeRequest program, List<List<TaskSnapshot>> snapshots) {
    public PublicationPayload {
        snapshots = List.copyOf(snapshots.stream().map(List::copyOf).toList());
        if (schemaVersion != 1) {
            throw new IllegalArgumentException("Unsupported publication payload version");
        }
    }
}
