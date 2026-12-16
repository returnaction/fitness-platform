package io.github.returnaction.fitness.challenge.progress.service;

import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import io.github.returnaction.fitness.challenge.review.dto.ReviewDecision;
import io.github.returnaction.fitness.challenge.review.repository.ReviewAdmissionRepository;
import io.github.returnaction.fitness.challenge.review.service.ReviewAdmissionService;
import java.time.Clock;
import java.time.Duration;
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
    private static final Duration APPEAL_WINDOW = Duration.ofHours(24);

    private final TaskProgressRepository taskProgressRepo;
    private final ReviewAdmissionRepository reviewAdmissionRepo;
    private final ReviewAdmissionService reviewAdmissionService;
    private final Clock clock;

    /** В PostgreSQL сравниваем с точностью до микросекунды, не округляя последний момент вверх. */
    public static Instant appealCutoff(Instant now) {
        return now.truncatedTo(ChronoUnit.MICROS).minus(APPEAL_WINDOW);
    }

    /** Право прекращается ровно через сутки, независимо от следующего запуска планировщика. */
    public static boolean appealExpired(Instant decidedAt, Instant now) {
        return decidedAt != null && !decidedAt.isAfter(appealCutoff(now));
    }

    /** Применяет подтверждение Video Proof в транзакции Inbox с заблокированным участником и заданием. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void failUpload(UUID participantId, UUID taskId) {
        if (taskProgressRepo.failUpload(participantId, taskId) == 1) {
            eliminate(List.of(participantId), clock.instant());
        }
    }

    /** Использует только вердикт и момент решения, сохраняя препятствия по другим заданиям. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void applyDecision(UUID participantId, ReviewDecision decision, Instant now) {
        switch (decision.verdict()) {
            case APPROVE -> taskProgressRepo.setReviewResult(participantId, decision.taskId(), "COMPLETED");
            case DISAPPROVE_TECHNIQUE -> {
                if (!appealExpired(decision.decidedAt(), now)) {
                    taskProgressRepo.setReviewResult(participantId, decision.taskId(), "AWAITING_APPEAL");
                    taskProgressRepo.awaitDecision(participantId, now);
                    reviewAdmissionService.reconcile(participantId);
                } else {
                    failReview(participantId, decision.taskId(), now);
                }
            }
            case REJECT_UNSUITABLE_CONTENT, DISAPPROVE_WRONG_EXERCISE_OR_REPS ->
                failReview(participantId, decision.taskId(), now);
            default -> throw new IllegalArgumentException("Invalid review verdict");
        }
    }

    /** Завершает проверку с окончательным отказом и учитывает его в участии. */
    private void failReview(UUID participantId, UUID taskId, Instant now) {
        taskProgressRepo.setReviewResult(participantId, taskId, "FAILED");
        eliminate(List.of(participantId), now);
    }

    /** Закрывает пропущенные задания и истёкшие права, не затрагивая время проверки видео. */
    @Scheduled(cron = "${challenge.task-deadline.cron}", zone = "UTC")
    @Transactional
    public void expireMissedTasks() {
        List<UUID> participants = taskProgressRepo.lockOverdueParticipants(nowMicros(), BATCH_SIZE);
        if (!participants.isEmpty()) {
            Instant checkedAt = nowMicros();
            taskProgressRepo.failMissedTasks(participants, checkedAt);
            eliminate(participants, checkedAt);
        }
        List<UUID> expired = taskProgressRepo.lockExpiredAppeals(appealCutoff(clock.instant()), BATCH_SIZE);
        if (!expired.isEmpty()) {
            Instant checkedAt = nowMicros();
            taskProgressRepo.expireAppeals(expired, appealCutoff(checkedAt));
            eliminate(expired, checkedAt);
        }
    }

    /** Сверяет допуски лишь для тех, у кого изменился итог участия. */
    private void eliminate(List<UUID> participants, Instant now) {
        taskProgressRepo.cancelAppealsOnFailedDays(participants);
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
