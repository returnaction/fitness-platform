package io.github.returnaction.fitness.challenge.review.service;

import static io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus.ACTIVE;
import static io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus.AWAITING_DECISION;

import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.review.repository.ReviewAdmissionRepository;
import io.github.returnaction.fitness.challenge.review.repository.projection.ReviewCandidate;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Ведёт версию допуска и события Moderation в транзакции изменения участия или приёма видео. */
@Service
@RequiredArgsConstructor
public class ReviewAdmissionService {

    private final ReviewAdmissionRepository reviewAdmissionRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** Подтверждает только текущую версию конкретной отправки. Отсутствие контекста не означает отзыв. */
    @Transactional(readOnly = true)
    public Optional<CheckReviewAdmissionResponse> check(UUID admissionId, long version, UUID submissionId, UUID taskId) {
        return reviewAdmissionRepo.findAdmission(admissionId).flatMap(row -> {
            boolean active = row.getSubmissionId().equals(submissionId) && row.getTaskId().equals(taskId)
                && row.getAdmissionVersion() == version && "ADMITTED".equals(row.getAdmissionState())
                && "ADMITTED".equals(eligibility(row));
            // Снимок чтения ещё может не видеть своевременный BeginProofUpload до его commit.
            if (active && hasExpiredTask(row, clock.instant())) {
                return Optional.empty();
            }
            return Optional.of(CheckReviewAdmissionResponse.newBuilder()
                .setAdmissionVersion(row.getAdmissionVersion())
                .setStatus(active ? ReviewAdmissionStatus.ACTIVE : ReviewAdmissionStatus.INACTIVE)
                .build());
        });
    }

    /** Пересматривает готовые отправки под блокировкой участника при изменении его положения. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reconcile(UUID participantId) {
        for (ReviewCandidate candidate : reviewAdmissionRepo.pending(participantId)) {
            update(candidate, candidate.getAssetId());
        }
    }

    /** Сохраняет первый факт готовности либо переход с прежним ID и большей версией. */
    void update(ReviewCandidate row, UUID assetId) {
        Instant now = clock.instant();
        // Здесь участник уже заблокирован, исход предыдущей выдачи окончателен.
        String state = hasExpiredTask(row, now) ? "REVOKED" : eligibility(row);
        if (state.equals(row.getAdmissionState())) {
            return;
        }

        boolean first = row.getAdmissionId() == null;
        UUID admissionId = first ? UUID.randomUUID() : row.getAdmissionId();
        long version = first ? 1 : row.getAdmissionVersion() + 1;
        reviewAdmissionRepo.saveAdmission(row.getId(), assetId, admissionId, state, version);

        if ("ADMITTED".equals(state)) {
            String payload = objectMapper.writeValueAsString(Map.of(
                "submissionId", row.getSubmissionId(), "taskId", row.getTaskId(),
                "admissionId", admissionId, "admissionVersion", version,
                "assetId", assetId, "assetGeneration", 1, "taskSnapshot", snapshot(row)));
            reviewAdmissionRepo.enqueue("proof.review_admitted", row.getSubmissionId(), payload, now);
        } else if ("ADMITTED".equals(row.getAdmissionState()) || (!first && "REVOKED".equals(state))) {
            String payload = objectMapper.writeValueAsString(Map.of(
                "submissionId", row.getSubmissionId(), "taskId", row.getTaskId(),
                "admissionId", admissionId, "admissionVersion", version, "revokedAt", now.toString(),
                "reasonCode", "WAITING".equals(state) ? "APPEAL_PENDING" : "PARTICIPATION_ENDED"));
            reviewAdmissionRepo.enqueue("proof.review_admission_revoked", row.getSubmissionId(), payload, now);
        }
    }

    /** Учитывает пропуск срока до фоновой фиксации выбытия, исключая начатые передачи. */
    private static boolean hasExpiredTask(ReviewCandidate row, Instant now) {
        Instant deadline = row.getFirstUnstartedDeadline();
        return deadline != null && !now.isBefore(deadline);
    }

    /** Апелляция задерживает только последующие дни. Выбытие отменяет проверку остальных записей. */
    private static String eligibility(ReviewCandidate row) {
        if ((row.getParticipantStatus() != ACTIVE && row.getParticipantStatus() != AWAITING_DECISION)
            || !("ACTIVE".equals(row.getChallengeStatus()) || "AWAITING_RESULTS".equals(row.getChallengeStatus()))
            || !"UNDER_REVIEW".equals(row.getTaskStatus())) {
            return "REVOKED";
        }
        return row.getEarlierAppeal() ? "WAITING" : "ADMITTED";
    }

    /** Берёт опубликованные условия Challenge и отдельную числовую цель без сведений об игроке. */
    private TaskSnapshot snapshot(ReviewCandidate row) {
        TaskSnapshot exercise = objectMapper.readValue(row.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = objectMapper.readValue(row.getTargetSnapshot(), TaskSnapshot.Target.class);
        return new TaskSnapshot(
            1,
            exercise.exerciseId(),
            exercise.variationId(),
            exercise.exerciseName(),
            exercise.variationName(),
            exercise.description(),
            exercise.instructions(),
            target
        );
    }
}
