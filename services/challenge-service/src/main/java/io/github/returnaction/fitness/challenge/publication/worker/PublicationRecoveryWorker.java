package io.github.returnaction.fitness.challenge.publication.worker;

import io.github.returnaction.fitness.challenge.program.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Планировщик публикации. Подбирает незавершённые заявки из PostgreSQL и передаёт их сервису, чтобы
 * продолжить после задержки или перезапуска.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class PublicationRecoveryWorker {

    private final ChallengeCreationOperationRepository operations;
    private final ChallengePublicationService publication;

    /**
     * Выполняет один проход по расписанию.
     *
     * <ol>
     *   <li>Запрашивает ID заявок, для которых пришло время повтора.</li>
     *   <li>Для каждой вызывает {@code resumePublication}: сохранённое состояние определяет, нужен
     *       резерв, создание челленджа или возврат.</li>
     *   <li>При сбое одной заявки записывает её ID и тип ошибки в журнал и продолжает со следующей.</li>
     * </ol>
     */
    @Scheduled(cron = "${challenge.resume-pending-operations.cron}")
    public void recover() {
        for (UUID id : operations.dueOperations()) {
            try {
                publication.resumePublication(id);
            } catch (RuntimeException ex) {
                log.warn("Publication recovery failed: operation={}, type={}", id, ex.getClass().getSimpleName());
            }
        }
    }
}
