package io.github.returnaction.fitness.videoproof.review.service;

import io.github.returnaction.fitness.videoproof.review.repository.ReviewOutboxRepository;
import io.github.returnaction.fitness.videoproof.review.repository.projection.ReviewEventRow;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Отделяет восстановление, чтение и подтверждение от сетевого вызова Challenge. */
@Service
@RequiredArgsConstructor
public class ReviewOutbox {
    private final ReviewOutboxRepository reviewOutboxRepo;

    /** Восстанавливает события для готовых файлов 031 без повторной сборки и без замены прежнего ID. */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void backfill() {
        reviewOutboxRepo.insertReady(null);
    }

    /** Возвращает следующую пачку, в начале прохода курсор пуст. */
    @Transactional(readOnly = true)
    public List<ReviewEventRow> pending(ReviewEventRow after, int batchSize) {
        return reviewOutboxRepo.pending(after == null ? null : after.getCreatedAt(),
            after == null ? null : after.getEventId(), batchSize);
    }

    /** Помечает подтверждённые события одной короткой записью после gRPC. */
    @Transactional
    public void acknowledge(List<UUID> eventIds) {
        reviewOutboxRepo.acknowledge(eventIds);
    }
}
