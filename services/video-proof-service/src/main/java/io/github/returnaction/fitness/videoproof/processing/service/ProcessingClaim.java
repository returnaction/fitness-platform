package io.github.returnaction.fitness.videoproof.processing.service;

import java.time.Instant;
import java.util.UUID;

/** Для последней сверки leaseUntil отсутствует и запускать сборку нельзя. */
public record ProcessingClaim(UUID jobId, int attemptCount, Instant leaseUntil) {
    public boolean reconciling() {
        return leaseUntil == null;
    }
}
