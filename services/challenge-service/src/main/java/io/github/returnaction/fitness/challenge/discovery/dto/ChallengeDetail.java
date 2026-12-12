package io.github.returnaction.fitness.challenge.discovery.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Полная публичная карточка программы и состава на момент чтения.
 */
public record ChallengeDetail(UUID challengeId,
                              String title,
                              String description,
                              ChallengeMode mode,
                              ChallengeStatus status,
                              long stakeAmount,
                              int minParticipants,
                              Integer maxParticipants,
                              int joined,
                              ChallengeStartMode startMode,
                              Instant scheduledAt,
                              @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean insufficientParticipantsAtStart,
                              @JsonInclude(JsonInclude.Include.NON_NULL) RefundStatus myRefundStatus,
                              List<Day> days,
                              List<Participant> participants) {
    /**
     * Фиксирует порядок дней и участников для ответа.
     */
    public ChallengeDetail {
        days = List.copyOf(days);
        participants = List.copyOf(participants);
    }

    /**
     * День программы с назначенными границами и заданиями.
     */
    public record Day(short dayNumber, Instant opensAt, Instant deadlineAt, List<Task> tasks) {
        public Day {
            tasks = List.copyOf(tasks);
        }
    }

    /**
     * Сохранённое при публикации задание.
     */
    public record Task(UUID taskId,
                       short position,
                       short exerciseId,
                       short variationId,
                       String exerciseName,
                       String variationName,
                       String description,
                       String instructions,
                       TaskSnapshot.Target target) {
    }

    /**
     * Публичное представление участника без внутреннего идентификатора.
     */
    public record Participant(UUID publicProfileId, String nickname, boolean isCreator) {
    }
}
