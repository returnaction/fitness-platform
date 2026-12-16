package io.github.returnaction.fitness.moderation.review.service;

import io.github.returnaction.fitness.moderation.review.client.ExerciseCatalogClient;
import io.github.returnaction.fitness.moderation.review.dto.Assessment;
import io.github.returnaction.fitness.moderation.review.dto.DecisionReceipt;
import io.github.returnaction.fitness.moderation.review.dto.DecisionRequest;
import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import io.github.returnaction.fitness.moderation.review.exception.ReviewException;
import io.grpc.StatusRuntimeException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Отделяет повтор и внешние проверки от атомарной записи решения. */
@Service
@RequiredArgsConstructor
public class DecisionService {
    private static final Set<String> REASONS = Set.of(
        "Другое упражнение", "Другой вариант", "Мало повторений", "Не выдержано время");
    private final DecisionTransactions decisionTransactions;
    private final ReviewService reviewService;
    private final ExerciseCatalogClient exerciseCatalogClient;
    private final ObjectMapper objectMapper;

    /** Десериализованное тело имеет стабильный порядок полей независимо от порядка ключей JSON. */
    public DecisionReceipt decide(UUID actor, UUID caseId, UUID key, UUID requestId, DecisionRequest command,
                                  String authorization) {
        byte[] digest = hash(key.toString());
        byte[] fingerprint = hash(caseId + ":" + objectMapper.writeValueAsString(command));
        DecisionReceipt saved = decisionTransactions.replay(actor, digest, fingerprint);
        if (saved != null) {
            return saved;
        }
        try {
            validate(command);
            ModerationReviewCaseEntity review = reviewService.find(caseId);
            DecisionTransactions.requireOpen(review, command);
            if (command.observed() != null && command.observed().exerciseId() != null) {
                exerciseCatalogClient.validate(command.observed(), authorization);
            }
            if (!reviewService.active(review)) {
                throw new ReviewException("admission_inactive");
            }
        } catch (ReviewException | StatusRuntimeException failure) {
            // Между первым чтением ключа и отказом мог завершиться первоначальный запрос.
            saved = decisionTransactions.replay(actor, digest, fingerprint);
            if (saved != null) {
                return saved;
            }
            throw failure;
        }
        return decisionTransactions.record(actor, caseId, requestId, command, digest, fingerprint);
    }

    /** Проверяет только форму и словарь. Наблюдение не определяет вердикт. */
    private static void validate(DecisionRequest command) {
        String reason = command.reason();
        boolean valid = switch (command.verdict()) {
            case "APPROVE" -> reason == null;
            case "DISAPPROVE_WRONG_EXERCISE_OR_REPS" -> reason != null && REASONS.contains(reason);
            case "DISAPPROVE_TECHNIQUE" -> "Нарушена техника".equals(reason);
            case "REJECT_UNSUITABLE_CONTENT" -> "Неподходящее видео".equals(reason) && command.observed() == null;
            default -> false;
        };
        if (!valid || !validAssessment(command.observed())) {
            throw new ReviewException("validation_error");
        }
    }

    /** Неизвестные значения остаются пустыми, ноль является измерением. */
    private static boolean validAssessment(Assessment observation) {
        if (observation == null) {
            return true;
        }
        String unit = observation.unit();
        String technique = observation.technique();
        return validId(observation.exerciseId()) && validId(observation.variationId())
            && (observation.exerciseId() != null || observation.variationId() == null)
            && (technique == null || "CORRECT".equals(technique) || "INCORRECT".equals(technique))
            && (observation.value() == null ? unit == null
                : observation.value() >= 0 && ("REP".equals(unit) || "SECOND".equals(unit)));
    }

    /** Диапазон ID каталога v1. */
    private static boolean validId(Integer id) {
        return id == null || id > 0 && id <= Short.MAX_VALUE;
    }

    /** В БД попадает только отпечаток ключа или команды. */
    private static byte[] hash(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
