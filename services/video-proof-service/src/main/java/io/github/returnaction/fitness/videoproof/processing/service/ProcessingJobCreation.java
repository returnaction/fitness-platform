package io.github.returnaction.fitness.videoproof.processing.service;

import io.github.returnaction.fitness.videoproof.processing.repository.ProcessingJobCreationRepository;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Создаёт одну задачу на подтверждённую передачу без обращения к брокеру. */
@Service
@RequiredArgsConstructor
public class ProcessingJobCreation {
    private final ProcessingJobCreationRepository processingJobCreationRepo;

    /** Вызывается в транзакции подтверждения. Пропущенная вставка откатывает и доставку. */
    public void create(UUID submissionId) {
        if (processingJobCreationRepo.insert(UUID.randomUUID(), submissionId) != 1) {
            throw new DataIntegrityViolationException("Не создана задача сборки видео");
        }
    }

    /** Один проход при старте восстанавливает задачи для передач, загруженных до обновления. */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void backfill() {
        List<UUID> submissions = processingJobCreationRepo.findMissingSubmissions();
        if (!submissions.isEmpty()) {
            UUID[] jobIds = submissions.stream().map(id -> UUID.randomUUID()).toArray(UUID[]::new);
            processingJobCreationRepo.insertMissing(jobIds, submissions.toArray(UUID[]::new));
        }
    }
}
