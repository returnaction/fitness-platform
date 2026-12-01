package io.github.returnaction.fitness.challenge.publication.service;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.List;

/**
 * Помогает отличить повтор той же программы от другой заявки с тем же ключом. Для сравнения использует
 * содержимое программы, включая ставку и позиции заданий.
 */
@Component
@RequiredArgsConstructor
public class PublicationRequestFingerprint {

    private final ObjectMapper objectMapper;

    /**
     * Сравнивает сохранённый и полученный отпечатки. Если они различаются, останавливает повторную
     * публикацию с конфликтом ключа.
     */
    static void requireMatch(byte[] saved, byte[] submitted) {
        if (!MessageDigest.isEqual(saved, submitted)) {
            throw new IdempotencyKeyConflictException();
        }
    }

    /**
     * Вычисляет отпечаток программы для поиска изменений при повторе.
     *
     * <ol>
     *   <li>Упорядочивает копию программы по номерам дней и позициям заданий.</li>
     *   <li>Записывает эту копию в JSON и вычисляет SHA-256 по полученным байтам.</li>
     * </ol>
     */
    public byte[] calculate(CreateChallengeRequest request) {
        CreateChallengeRequest orderedRequest = new CreateChallengeRequest(
            request.title(),
            request.description(),
            request.mode(),
            request.visibility(),
            request.stakeAmount(),
            request.participants(),
            request.start(),
            orderedDays(request)
        );
        byte[] bytes = objectMapper.writeValueAsBytes(orderedRequest);
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
    /**
     * Возвращает дни и задания в стабильном порядке для вычисления отпечатка.
     */
    private List<CreateChallengeRequest.Day> orderedDays(CreateChallengeRequest request) {
        if (request.days() == null) {
            return null;
        }
        Comparator<CreateChallengeRequest.Day> byDay =
            Comparator.comparing(CreateChallengeRequest.Day::dayNumber, Comparator.nullsFirst(Integer::compare));
        Comparator<CreateChallengeRequest.Task> byPosition =
            Comparator.comparing(CreateChallengeRequest.Task::position, Comparator.nullsFirst(Integer::compare));
        return request.days().stream()
            .sorted(Comparator.nullsFirst(byDay))
            .map(day -> {
                if (day == null || day.tasks() == null) {
                    return day;
                }
                List<CreateChallengeRequest.Task> orderedTasks = day.tasks().stream()
                    .sorted(Comparator.nullsFirst(byPosition))
                    .toList();

                return new CreateChallengeRequest.Day(day.dayNumber(), orderedTasks);
            })
            .toList();
    }
}
