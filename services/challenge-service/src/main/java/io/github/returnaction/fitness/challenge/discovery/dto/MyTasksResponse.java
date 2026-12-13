package io.github.returnaction.fitness.challenge.discovery.dto;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Задания всех подходящих турниров игрока на момент serverTime.
 */
public record MyTasksResponse(Instant serverTime, List<ChallengeTasks> items) {

    public MyTasksResponse {
        items = List.copyOf(items);
    }

    /**
     * Турнир с доступными сейчас заданиями игрока.
     */
    public record ChallengeTasks(UUID challengeId, String title, CurrentDay currentDay) {
        public ChallengeTasks {
            Objects.requireNonNull(currentDay);
        }
    }

    /**
     * Границы дня передаются в UTC, упражнения идут в порядке position.
     */
    public record CurrentDay(int dayNumber, Instant opensAt, Instant deadlineAt, List<PublishedTask> tasks) {
        public CurrentDay {
            tasks = List.copyOf(tasks);
            if (tasks.isEmpty()) {
                throw new IllegalArgumentException("Для текущего дня требуется хотя бы одно задание");
            }
        }
    }
}
