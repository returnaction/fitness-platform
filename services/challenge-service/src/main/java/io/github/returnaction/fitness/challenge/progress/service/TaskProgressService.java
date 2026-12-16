package io.github.returnaction.fitness.challenge.progress.service;

import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import io.github.returnaction.fitness.challenge.review.repository.ReviewAdmissionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Фиксирует окончательный провал задания, выбытие игрока и отзыв допусков вместе. */
@Service
@RequiredArgsConstructor
public class TaskProgressService {

    private static final int BATCH_SIZE = 20;

    private final TaskProgressRepository taskProgressRepo;
    private final ReviewAdmissionRepository reviewAdmissionRepo;
    private final Clock clock;

    /** Применяет подтверждение Video Proof в транзакции Inbox с заблокированным участником и заданием. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void failUpload(UUID participantId, UUID taskId) {
        if (taskProgressRepo.failUpload(participantId, taskId) == 1) {
            eliminate(List.of(participantId), clock.instant());
        }
    }

    /** Закрывает пропущенные задания, не затрагивая начатую вовремя загрузку даже спустя час. */
    @Scheduled(cron = "${challenge.task-deadline.cron}", zone = "UTC")
    @Transactional
    public void expireMissedTasks() {
        List<UUID> participants = taskProgressRepo.lockOverdueParticipants(nowMicros(), BATCH_SIZE);
        if (!participants.isEmpty()) {
            Instant checkedAt = nowMicros();
            taskProgressRepo.failMissedTasks(participants, checkedAt);
            eliminate(participants, checkedAt);
        }
    }

    /** Сверяет допуски лишь для тех, у кого изменился итог участия. */
    private void eliminate(List<UUID> participants, Instant now) {
        List<UUID> eliminated = taskProgressRepo.eliminate(participants, now);
        if (!eliminated.isEmpty()) {
            reviewAdmissionRepo.revokeForEliminated(eliminated, now);
        }
    }

    /** Исключает округление JDBC вверх на последней наносекунде до срока. */
    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
