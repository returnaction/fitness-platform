package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Day;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Task;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeVisibility;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PublicationRequestFingerprintTest {

    private final PublicationRequestFingerprint fingerprint = new PublicationRequestFingerprint(JsonMapper.builder().build());
    private final Task squat = task(1, 1);
    private final Task pushUp = task(2, 2);
    private final Day first = new Day(1, List.of(squat, pushUp));
    private final Day second = new Day(2, List.of(squat));

    @Test
    void ignoresArrayOrderWhenNumbersStayTheSame() {
        byte[] original = fingerprint.calculate(request(10, first, second));
        CreateChallengeRequest reordered = request(10, second, new Day(1, List.of(pushUp, squat)));

        assertThat(original).hasSize(32).containsExactly(fingerprint.calculate(reordered));
    }

    @Test
    void includesStakeInFingerprint() {
        assertThat(fingerprint.calculate(request(10, first, second)))
            .isNotEqualTo(fingerprint.calculate(request(20, first, second)));
    }

    @Test
    void detectsReassignedTaskPositions() {
        Day swapped = new Day(1, List.of(task(1, 2), task(2, 1)));
        assertThat(fingerprint.calculate(request(10, first, second)))
            .isNotEqualTo(fingerprint.calculate(request(10, swapped, second)));
    }

    private static Task task(int position, int exercise) {
        return new Task(position, (short) exercise, (short) exercise, "REPETITIONS", 10L);
    }

    private static CreateChallengeRequest request(long stake, Day... days) {
        return new CreateChallengeRequest("Тренировка", null, ChallengeMode.GROUP, ChallengeVisibility.PUBLIC,
            stake, new CreateChallengeRequest.Participants(2, 3),
            new CreateChallengeRequest.Start(ChallengeStartMode.WHEN_FULL, null, new CreateChallengeRequest.Extension(0, null)),
            List.of(days));
    }
}
