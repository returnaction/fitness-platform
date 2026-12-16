package io.github.returnaction.fitness.challenge.review.service;

import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;
import io.github.returnaction.fitness.challenge.review.dto.ReviewDecision;
import io.github.returnaction.fitness.challenge.review.dto.VideoFact;
import io.github.returnaction.fitness.challenge.review.repository.ReviewAdmissionRepository;
import io.github.returnaction.fitness.challenge.review.repository.VideoInboxRepository;
import io.github.returnaction.fitness.challenge.review.repository.projection.ReviewCandidate;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Применяет один факт, его Inbox и последствия для участия одним коммитом. */
@Slf4j
@Service
@RequiredArgsConstructor
public class VideoEventService {

    private final VideoInboxRepository videoInboxRepo;
    private final ReviewAdmissionRepository reviewAdmissionRepo;
    private final TaskProgressService taskProgressService;
    private final ReviewAdmissionService reviewAdmissionService;
    private final Clock clock;

    /** Точный повтор ничего не меняет. Сбой до commit позволяет повторить только эту запись пачки. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void accept(ReviewEvent event) {
        boolean decision = event.getData().hasModerationReviewDecided();
        String consumer = decision ? "challenge.moderation" : "challenge.video";
        UUID eventId = UUID.fromString(event.getEventId());
        byte[] digest = digest(event);
        if (videoInboxRepo.record(consumer, eventId, digest, clock.instant()) == 0) {
            if (!videoInboxRepo.matches(consumer, eventId, digest)) {
                quarantine(eventId, digest, "ID_CONFLICT");
            }
            return;
        }

        if (decision) {
            ReviewDecision.read(event).ifPresentOrElse(
                result -> applyDecision(result, eventId, digest),
                () -> quarantine(eventId, digest, "INVALID_EVENT"));
        } else {
            VideoFact.read(event).ifPresentOrElse(
                fact -> apply(fact, eventId, digest),
                () -> quarantine(eventId, digest, "INVALID_EVENT"));
        }
    }

    /** После отзыва подтверждает устаревшее событие без изменения итогов или продления права. */
    private void applyDecision(ReviewDecision decision, UUID eventId, byte[] digest) {
        UUID participantId = reviewAdmissionRepo.lockParticipantByAdmission(decision.admissionId())
            .orElseThrow(() -> new IllegalStateException("Missing review admission"));
        ReviewCandidate row = reviewAdmissionRepo.findAdmission(decision.admissionId()).orElseThrow();
        Instant now = clock.instant();
        if (!row.getSubmissionId().equals(decision.submissionId()) || !row.getTaskId().equals(decision.taskId())) {
            quarantine(eventId, digest, "BINDING_MISMATCH");
        } else if (ReviewAdmissionService.current(row, decision.admissionVersion(), now)
            && !ReviewAdmissionService.hasExpiredTask(row, now)) {
            if (reviewAdmissionRepo.recordDecision(row.getId(), decision.decisionId(), decision.verdict().name(),
                decision.reason(), decision.decidedAt()) == 0) {
                quarantine(eventId, digest, "DECISION_CONFLICT");
                return;
            }
            taskProgressService.applyDecision(participantId, decision, now);
        }
    }

    /** Сверяет разрешение после блокировки. При отсутствии зависимости откатывает Inbox для повтора. */
    private void apply(VideoFact fact, UUID eventId, byte[] digest) {
        UUID participantId = reviewAdmissionRepo.lockParticipant(fact.authorizationId())
            .orElseThrow(() -> new IllegalStateException("Missing proof authorization"));
        ReviewCandidate row = reviewAdmissionRepo.lockCandidate(fact.authorizationId());
        if (row == null) {
            throw new IllegalStateException("Missing participant task");
        }
        if (!row.getSubmissionId().equals(fact.submissionId()) || !row.getTaskId().equals(fact.taskId())) {
            quarantine(eventId, digest, "BINDING_MISMATCH");
        } else if (row.getAssetId() != null) {
            if (!row.getAssetId().equals(fact.assetId())) {
                quarantine(eventId, digest, "ASSET_CONFLICT");
            }
        } else if (fact.assetId() == null) {
            taskProgressService.failUpload(participantId, fact.taskId());
        } else if ("UNDER_REVIEW".equals(row.getTaskStatus())) {
            reviewAdmissionService.update(row, fact.assetId());
        } else {
            quarantine(eventId, digest, "STATE_CONFLICT");
        }
    }

    /** Сохраняет отдельную отметку для каждого конфликтующего варианта без изменения исходного Inbox. */
    private void quarantine(UUID eventId, byte[] digest, String reason) {
        String consumer = "quarantine:" + reason + ":" + HexFormat.of().formatHex(digest);
        if (videoInboxRepo.record(consumer, eventId, digest, clock.instant()) == 1) {
            log.error("Video review event quarantined, event_id={}, reason={}", eventId, reason);
        }
    }

    /** Включает в отпечаток весь конверт, включая время и тип события. */
    private static byte[] digest(ReviewEvent event) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(event.toByteArray());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
