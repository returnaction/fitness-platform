package io.github.returnaction.fitness.challenge.publication.validation;

import java.time.Clock;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeVisibility;
import org.jspecify.annotations.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.validation.Errors;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidProgramException;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.beanvalidation.SpringValidatorAdapter;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.Validator;

import java.util.HashSet;
import java.util.List;

/**
 * Проверяет условия публикации, которые зависят от нескольких полей или элементов программы.
 */
@Component
@RequiredArgsConstructor
public class ChallengeProgramValidator implements Validator {

    private final SpringValidatorAdapter beanValidator;

    private final Clock clock;

    public void validateNew(CreateChallengeRequest request) {
        var errors = new BeanPropertyBindingResult(request, "program");
        beanValidator.validate(request, errors);
        validate(request, errors);
        if (errors.hasErrors()) {
            throw new InvalidProgramException(errors.getFieldErrors());
        }
    }

    @Override
    public boolean supports(@NonNull Class<?> type) {
        return CreateChallengeRequest.class.equals(type);
    }

    @Override
    public void validate(@NonNull Object target, @NonNull Errors errors) {
        var request = (CreateChallengeRequest) target;
        if (request.visibility() != null && request.visibility() != ChallengeVisibility.PUBLIC) {
            errors.rejectValue("visibility", "invalid_value");
        }
        validateParticipants(request, errors);
        validateStart(request, errors);
        validateDays(request.days(), errors);
    }

    private void validateParticipants(CreateChallengeRequest request, Errors errors) {
        var participants = request.participants();
        if (participants == null) {
            return; // Обязательность participants уже проверяет @NotNull.
        }

        Integer min = participants.min();
        Integer max = participants.max();

        if (request.mode() == ChallengeMode.HEAD_TO_HEAD) {
            if (min != null && min != 2) {
                errors.rejectValue("participants.min", "out_of_range");
            }
            if (max == null) {
                errors.rejectValue("participants.max", "required");
            } else if (max != 2) {
                errors.rejectValue("participants.max", "out_of_range");
            }
            return;
        }

        if (min != null && max != null && max < min) {
            errors.rejectValue("participants.max", "out_of_range");
        }

        if (max == null && request.start() != null
            && request.start().mode() == ChallengeStartMode.WHEN_FULL) {
            errors.rejectValue("participants.max", "required");
        }
    }

    private void validateStart(CreateChallengeRequest request, Errors errors) {
        var start = request.start();
        if (start == null || start.mode() == null) {
            return; // Обязательность этих полей уже проверяет @NotNull.
        }

        if (start.mode() == ChallengeStartMode.AT_SCHEDULE && start.scheduledAt() == null) {
            errors.rejectValue("start.scheduledAt", "required");
        }

        if (start.scheduledAt() != null && !start.scheduledAt().isAfter(clock.instant())) {
            errors.rejectValue("start.scheduledAt", "invalid_value");
        }

        if (start.mode() == ChallengeStartMode.WHEN_FULL && start.scheduledAt() != null) {
            errors.rejectValue("start.scheduledAt", "invalid_value");
        }
    }

    private void validateDays(List<CreateChallengeRequest.Day> days, Errors errors) {
        if (days == null) {
            return;
        }

        var dayNumbers = new HashSet<Integer>();
        for (int i = 0; i < days.size(); i++) {
            var day = days.get(i);
            if (day == null) {
                continue;
            }

            String path = "days[" + i + "]";
            Integer number = day.dayNumber();
            if (number != null) {
                // При N днях уникальные номера от 1 до N образуют полную программу.
                if (number > days.size()) {
                    errors.rejectValue(path + ".dayNumber", "out_of_range");
                } else if (!dayNumbers.add(number)) {
                    errors.rejectValue(path + ".dayNumber", "invalid_value");
                }
            }
            validateTaskPositions(day.tasks(), path, errors);
        }
    }

    private void validateTaskPositions(List<CreateChallengeRequest.Task> tasks, String dayPath, Errors errors) {
        if (tasks == null) {
            return;
        }

        var positions = new HashSet<Integer>();
        for (int i = 0; i < tasks.size(); i++) {
            var task = tasks.get(i);
            if (task != null && task.position() != null && !positions.add(task.position())) {
                errors.rejectValue(dayPath + ".tasks[" + i + "].position", "invalid_value");
            }
        }
    }
}
