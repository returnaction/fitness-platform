package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse.Exercise;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse.Variation;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Day;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Extension;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Participants;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Start;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest.Task;
import java.time.Instant;
import java.util.List;

final class MyTasksProgramFixture {
    private MyTasksProgramFixture() {}

    static final String DUEL_TITLE = "Дуэль с Аней";
    static final String GROUP_TITLE = "Вечерняя группа";

    static ExerciseCatalogResponse catalog() {
        var standard = new Variation((short) 2, "STANDARD", "Standard", "Standard push-ups.",
            "Place your palms and toes on the floor, keep your body straight, lower yourself, then push back up.",
            1, 150, 1);
        var narrow = new Variation((short) 4, "NARROW", "Narrow Grip", "Push-ups with a narrow hand position.",
            "Place your palms closer than shoulder-width apart and perform controlled push-ups with a straight body.",
            1, 100, 1);
        var forearm = new Variation((short) 12, "STANDARD", "Forearm", "Standard forearm plank.",
            "Support yourself on your forearms and toes, keep your body straight, and hold the position for the specified number of seconds.",
            10, 600, 1);
        var exercises = List.of(
            new Exercise((short) 2, "PUSH_UP", "Push-ups", "Push-ups in the selected variation.",
                "REPETITIONS", (short) 2, List.of(standard, narrow)),
            new Exercise((short) 6, "PLANK", "Plank", "Static plank hold.",
                "DURATION", (short) 12, List.of(forearm)));
        return new ExerciseCatalogResponse(List.of(
            new ExerciseCatalogResponse.Category((short) 1, "BODYWEIGHT", "Bodyweight Exercises", exercises)));
    }

    static CreateChallengeRequest duel() {
        return new CreateChallengeRequest(DUEL_TITLE, null, ChallengeMode.HEAD_TO_HEAD, ChallengeVisibility.PUBLIC,
            100L, new Participants(2, 2), new Start(ChallengeStartMode.WHEN_FULL, null, new Extension(0, null)),
            List.of(new Day(1, List.of(plank(1, 30))), new Day(2, List.of(pushUps(20)))));
    }

    static CreateChallengeRequest group(Instant scheduledAt) {
        return new CreateChallengeRequest(GROUP_TITLE, null, ChallengeMode.GROUP, ChallengeVisibility.PUBLIC,
            100L, new Participants(3, 6), new Start(ChallengeStartMode.AT_SCHEDULE, scheduledAt, new Extension(0, null)),
            List.of(new Day(1, List.of(plank(2, 60), pushUps(10))), new Day(2, List.of(pushUps(15)))));
    }

    private static Task plank(int position, long seconds) {
        return new Task(position, (short) 6, (short) 12, "DURATION", seconds);
    }

    private static Task pushUps(long repetitions) {
        return new Task(1, (short) 2, (short) 4, "REPETITIONS", repetitions);
    }
}
