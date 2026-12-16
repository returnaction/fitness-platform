package io.github.returnaction.fitness.moderation.review.service;

import io.github.returnaction.fitness.moderation.review.repository.ReviewOutboxRepository;
import io.github.returnaction.fitness.moderation.review.repository.projection.ReviewEventRow;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Отделяет чтение и подтверждение от сетевого вызова Challenge. */
@Service
@RequiredArgsConstructor
public class ReviewOutbox {
    private final ReviewOutboxRepository reviewOutboxRepo;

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
