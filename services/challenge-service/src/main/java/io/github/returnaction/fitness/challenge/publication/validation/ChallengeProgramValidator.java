package io.github.returnaction.fitness.challenge.publication.validation;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;

/**
 * Проверяет условия публикации, которые зависят от нескольких полей или элементов программы.
 */
@Component
@RequiredArgsConstructor
public class ChallengeProgramValidator {

    private final Clock clock;

    /**
     * Проверяет новую программу до обращения к Catalog.
     *
     * <ol>
     *   <li>После проверки полей в контроллере разрешает только публичную публикацию.</li>
     *   <li>Сверяет число участников с режимом, условия старта и порядок дней и заданий.</li>
     *   <li>Если найдены ошибки, передаёт все накопленные пути полей в обработчик ответа.</li>
     * </ol>
     */
    public void validateNew(CreateChallengeRequest request) {
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(request, "program");
        if (request.visibility() != ChallengeVisibility.PUBLIC) {
            errors.rejectValue("visibility", "invalid_value");
        }
        validateParticipants(request, errors);
        validateStart(request, errors);
        validateDays(request.days(), errors);
        if (errors.hasErrors()) {
            throw new InvalidProgramException(errors.getFieldErrors());
        }
    }

    /**
     * Для дуэли проверяет ровно два места. Для группы сверяет минимум с максимумом и требует максимум,
     * если челлендж стартует при заполнении группы.
     */
    private void validateParticipants(CreateChallengeRequest request, Errors errors) {
        CreateChallengeRequest.Participants participants = request.participants();
        int min = participants.min();
        Integer max = participants.max();

        if (request.mode() == ChallengeMode.HEAD_TO_HEAD) {
            if (min != 2) {
                errors.rejectValue("participants.min", "out_of_range");
            }
            if (max == null) {
                errors.rejectValue("participants.max", "required");
            } else if (max != 2) {
                errors.rejectValue("participants.max", "out_of_range");
            }
            return;
        }

        if (max != null && max < min) {
            errors.rejectValue("participants.max", "out_of_range");
        }

        if (max == null && request.start().mode() == ChallengeStartMode.WHEN_FULL) {
            errors.rejectValue("participants.max", "required");
        }
    }

    /**
     * Для старта по расписанию требует будущую дату. Для старта при заполнении группы проверяет, что
     * автор не задал фиксированное время.
     */
    private void validateStart(CreateChallengeRequest request, Errors errors) {
        CreateChallengeRequest.Start start = request.start();
        Instant scheduledAt = start.scheduledAt();
        if (start.mode() == ChallengeStartMode.WHEN_FULL) {
            if (scheduledAt != null) {
                errors.rejectValue("start.scheduledAt", "invalid_value");
            }
        } else if (scheduledAt == null) {
            errors.rejectValue("start.scheduledAt", "required");
        } else if (!scheduledAt.isAfter(clock.instant())) {
            errors.rejectValue("start.scheduledAt", "invalid_value");
        }
    }

    /**
     * Проверяет, что номера дней укладываются в длину программы и не повторяются, затем передаёт задания
     * каждого дня на проверку позиций.
     */
    private void validateDays(List<CreateChallengeRequest.Day> days, Errors errors) {
        HashSet<Integer> dayNumbers = new HashSet<>();
        for (int i = 0; i < days.size(); i++) {
            CreateChallengeRequest.Day day = days.get(i);
            String path = "days[" + i + "]";
            int number = day.dayNumber();
            if (number > days.size()) {
                errors.rejectValue(path + ".dayNumber", "out_of_range");
            } else if (!dayNumbers.add(number)) {
                errors.rejectValue(path + ".dayNumber", "invalid_value");
            }
            validateTaskPositions(day.tasks(), path, errors);
        }
    }

    /**
     * Находит повторяющиеся позиции заданий внутри одного дня и привязывает ошибку к соответствующему
     * полю запроса.
     */
    private void validateTaskPositions(List<CreateChallengeRequest.Task> tasks, String dayPath, Errors errors) {
        HashSet<Integer> positions = new HashSet<>();
        for (int i = 0; i < tasks.size(); i++) {
            CreateChallengeRequest.Task task = tasks.get(i);
            if (!positions.add(task.position())) {
                errors.rejectValue(dayPath + ".tasks[" + i + "].position", "invalid_value");
            }
        }
    }
}
