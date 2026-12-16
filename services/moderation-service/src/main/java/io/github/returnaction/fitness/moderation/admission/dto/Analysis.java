package io.github.returnaction.fitness.moderation.admission.dto;

import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.PushUpEstimate;
import java.util.List;
import java.util.Optional;

/** Неизменяемая подсказка. Дополнительные пороги без разрешения на обучение не сохраняются. */
public record Analysis(String status, List<Integer> candidateCounts, String counterVersion) {

    /** Сохраняет порядок порогов версии счётчика. */
    public Analysis {
        candidateCounts = List.copyOf(candidateCounts);
    }

    /** Первое число служит подсказкой независимо от разрешения на обучение. */
    public Integer count() {
        return candidateCounts.isEmpty() ? null : candidateCounts.getFirst();
    }

    /** При неоднозначном или неполном ответе карточка должна дождаться следующей доставки. */
    public static Optional<Analysis> read(CountPushUpsResponse response) {
        if (response.hasDisabled()) {
            return Optional.of(new Analysis("DISABLED", List.of(), null));
        }
        if (response.hasNotRecognizedVersion() && !response.getNotRecognizedVersion().isBlank()) {
            return Optional.of(new Analysis("NOT_RECOGNIZED", List.of(), response.getNotRecognizedVersion()));
        }
        PushUpEstimate estimate = response.getOk();
        if (estimate.getCandidateCountsCount() == 3 && !estimate.getCounterVersion().isBlank()
            && estimate.getCandidateCountsList().stream().allMatch(value -> value >= 0)) {
            return Optional.of(new Analysis("SUCCESS", estimate.getCandidateCountsList(), estimate.getCounterVersion()));
        }
        return Optional.empty();
    }
}
