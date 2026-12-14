package io.github.returnaction.fitness.challenge.proof.dto;

import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import java.util.Optional;

/** Решение Challenge. Только при AUTHORIZED возвращаем данные разрешения. */
public record ProofAuthorizationResult(BeginProofUploadOutcome outcome,
                                       Optional<ProofUploadAuthorization> authorization) {

    public static ProofAuthorizationResult authorized(ProofUploadAuthorization proof) {
        return new ProofAuthorizationResult(BeginProofUploadOutcome.AUTHORIZED, Optional.of(proof));
    }

    public static ProofAuthorizationResult denied(BeginProofUploadOutcome outcome) {
        return new ProofAuthorizationResult(outcome, Optional.empty());
    }
}
