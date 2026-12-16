package io.github.returnaction.fitness.moderation.admission.dto;

import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.PushUpEstimate;
import java.util.Optional;

/** Неизменяемая подсказка. Дополнительные пороги без разрешения на обучение не сохраняются. */
public record Analysis(String status, Integer count, String counterVersion) {

    /** При неоднозначном или неполном ответе карточка должна дождаться следующей доставки. */
    public static Optional<Analysis> read(CountPushUpsResponse response) {
        if (response.hasDisabled()) {
            return Optional.of(new Analysis("DISABLED", null, null));
        }
        if (response.hasNotRecognizedVersion() && !response.getNotRecognizedVersion().isBlank()) {
            return Optional.of(new Analysis("NOT_RECOGNIZED", null, response.getNotRecognizedVersion()));
        }
        PushUpEstimate estimate = response.getOk();
        if (estimate.getCandidateCountsCount() == 3 && !estimate.getCounterVersion().isBlank()
            && estimate.getCandidateCountsList().stream().allMatch(value -> value >= 0)) {
            return Optional.of(new Analysis("SUCCESS", estimate.getCandidateCounts(0), estimate.getCounterVersion()));
        }
        return Optional.empty();
    }
}
