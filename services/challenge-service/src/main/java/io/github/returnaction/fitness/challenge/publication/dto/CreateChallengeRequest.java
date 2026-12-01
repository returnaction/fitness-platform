package io.github.returnaction.fitness.challenge.publication.dto;

import tools.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeVisibility;
import jakarta.validation.Valid;
import org.hibernate.validator.constraints.CodePointLength;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/**
 * Тело POST-запроса на публикацию челленджа.
 */
public record CreateChallengeRequest(
    @NotBlank @CodePointLength(max = 100) String title,
    @CodePointLength(max = 200) String description,
    @NotNull ChallengeMode mode,
    @NotNull ChallengeVisibility visibility,
    @NotNull @Positive Long stakeAmount,
    @NotNull @Valid Participants participants,
    @NotNull @Valid Start start,
    @NotNull @Size(min = 1, max = 30) List<@NotNull @Valid Day> days
) {
    /**
     * Копирует присланный список дней. Отсутствующие значения остаются доступны валидатору, который
     * укажет автору конкретное поле.
     */
    public CreateChallengeRequest {
        days = days == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(days));
    }

    /**
     * Границы набора участников: сколько нужно минимум и сколько может вступить максимум.
     */
    public record Participants(
        @NotNull @Min(2) Integer min,
        @Min(2) Integer max
    ) {
    }

    /**
     * Условия старта программы, включая назначенное время для старта по расписанию.
     */
    public record Start(
        @NotNull ChallengeStartMode mode,
        @JsonDeserialize(using = ScheduledAtDeserializer.class) Instant scheduledAt,
        @NotNull @Valid Extension extension
    ) {
    }

    /**
     * Параметры продления набора. В этой версии публикации число продлений равно нулю, интервал
     * передаётся как {@code null}.
     */
    public record Extension(
        @NotNull @Min(0) @Max(0) Integer maxCount,
        @JsonProperty(required = true) @Null Long intervalSeconds
    ) {
    }

    /**
     * Один день в запросе автора: его номер в программе и список заданий.
     */
    public record Day(
        @NotNull @Min(1) @Max(30) Integer dayNumber,
        @NotNull @Size(min = 1, max = 10) List<@NotNull @Valid Task> tasks
    ) {
        /**
         * Копирует присланные задания, сохраняя их порядок и возможность указать ошибки в исходных
         * позициях.
         */
        public Day {
            tasks = tasks == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(tasks));
        }
    }

    /**
     * Что выполнить в этот день: позиция задания, упражнение, его вариант и цель в повторах или секундах.
     */
    public record Task(
        @NotNull @Min(1) @Max(10) Integer position,
        @NotNull @Positive Short exerciseId,
        @NotNull @Positive Short variationId,
        @NotNull @Pattern(regexp = "REPETITIONS|DURATION") String metric,
        @NotNull @Positive Long targetValue
    ) {
    }
}
