package io.github.returnaction.fitness.challenge.review.dto;

import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ModerationReviewDecided;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewVerdict;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Проверенное решение Moderation. Момент решения хранится с точностью PostgreSQL. */
public record ReviewDecision(UUID decisionId, UUID admissionId, long admissionVersion,
                             UUID submissionId, UUID taskId, ReviewVerdict verdict, String reason, Instant decidedAt) {

    private static final Set<String> WRONG_EXERCISE_REASONS = Set.of(
        "Другое упражнение", "Другой вариант", "Мало повторений", "Не выдержано время");

    /** Проверяет оболочку, привязки и словарь причин решения v1. */
    public static Optional<ReviewDecision> read(ReviewEvent event) {
        ModerationReviewDecided decision = event.getData().getModerationReviewDecided();
        if (!"moderation".equals(event.getProducer()) || !"moderation.review_decided".equals(event.getEventType())
            || event.getSchemaVersion() != 1 || !event.hasOccurredAt() || !Timestamps.isValid(event.getOccurredAt())
            || !decision.hasDecidedAt() || !Timestamps.isValid(decision.getDecidedAt())
            || decision.getAdmissionVersion() < 1 || !validReason(decision)) {
            return Optional.empty();
        }
        try {
            UUID.fromString(decision.getCaseId());
            UUID submission = UUID.fromString(decision.getSubmissionId());
            if (!submission.equals(UUID.fromString(event.getCorrelationId()))) {
                return Optional.empty();
            }
            return Optional.of(new ReviewDecision(
                UUID.fromString(decision.getDecisionId()),
                UUID.fromString(decision.getAdmissionId()),
                decision.getAdmissionVersion(),
                submission,
                UUID.fromString(decision.getTaskId()),
                decision.getVerdict(),
                decision.hasReason() ? decision.getReason() : null,
                Instant.ofEpochSecond(decision.getDecidedAt().getSeconds(), decision.getDecidedAt().getNanos())
                    .truncatedTo(ChronoUnit.MICROS)
            ));
        } catch (IllegalArgumentException invalidId) {
            return Optional.empty();
        }
    }

    /** Не позволяет подменить причину отказа или передать её для APPROVE. */
    private static boolean validReason(ModerationReviewDecided decision) {
        return switch (decision.getVerdict()) {
            case APPROVE -> !decision.hasReason();
            case DISAPPROVE_WRONG_EXERCISE_OR_REPS -> WRONG_EXERCISE_REASONS.contains(decision.getReason());
            case DISAPPROVE_TECHNIQUE -> "Нарушена техника".equals(decision.getReason());
            case REJECT_UNSUITABLE_CONTENT -> "Неподходящее видео".equals(decision.getReason());
            default -> false;
        };
    }
}
