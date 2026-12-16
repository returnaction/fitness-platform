package io.github.returnaction.fitness.moderation.review.service;

import io.github.returnaction.fitness.moderation.review.dto.Assessment;
import io.github.returnaction.fitness.moderation.review.dto.DecisionReceipt;
import io.github.returnaction.fitness.moderation.review.dto.DecisionRequest;
import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import io.github.returnaction.fitness.moderation.review.exception.ReviewException;
import io.github.returnaction.fitness.moderation.review.repository.DecisionRepository;
import io.github.returnaction.fitness.moderation.review.repository.ReviewCaseRepository;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Атомарно фиксирует ровно один результат команды и одно событие на карточку. */
@Service
@RequiredArgsConstructor
public class DecisionTransactions {
    private final DecisionRepository decisionRepo;
    private final ReviewCaseRepository reviewCaseRepo;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /** Читает квитанцию независимо от текущего состояния допуска. */
    @Transactional(readOnly = true)
    public DecisionReceipt replay(UUID actor, byte[] digest, byte[] fingerprint) {
        DecisionRepository.SavedResponse saved = decisionRepo.find(actor, digest);
        if (saved == null) {
            return null;
        }
        if (!MessageDigest.isEqual(saved.getFingerprint(), fingerprint)) {
            throw new ReviewException("idempotency_key_conflict");
        }
        return objectMapper.readValue(saved.getBody(), DecisionReceipt.class);
    }

    /** Берёт блокировки в порядке ключ → дело, после ожидания сверяет состояние и версию. */
    @Transactional
    public DecisionReceipt record(UUID actor, UUID caseId, UUID requestId, DecisionRequest command,
                                  byte[] digest, byte[] fingerprint) {
        UUID operation = UUID.randomUUID();
        if (decisionRepo.reserve(operation, actor, digest, fingerprint) == 0) {
            return replay(actor, digest, fingerprint);
        }
        ModerationReviewCaseEntity review = reviewCaseRepo.lock(caseId)
            .orElseThrow(() -> new ReviewException("case_not_found"));
        requireOpen(review, command);
        Instant now = clock.instant();
        UUID decision = UUID.randomUUID();
        Assessment observation = command.observed();
        decisionRepo.recordDecision(decision, caseId, actor, command.verdict(), command.reason(),
            observation == null ? null : objectMapper.writeValueAsString(observation), now);
        decisionRepo.close(caseId, now, discardCandidates(command));
        decisionRepo.audit(actor, caseId, requestId, now);
        decisionRepo.enqueue(decision);
        DecisionReceipt receipt = new DecisionReceipt(decision, caseId, command.verdict(), "DECIDED", "RECORDED");
        decisionRepo.complete(operation, objectMapper.writeValueAsString(receipt), now);
        return receipt;
    }

    /** Reject приходит без наблюдения. При расхождении причины и оценки исключаем спорную запись. */
    private static boolean discardCandidates(DecisionRequest command) {
        Assessment observation = command.observed();
        return observation == null || observation.value() == null || !"REP".equals(observation.unit())
            || !Integer.valueOf(2).equals(observation.exerciseId()) || !Integer.valueOf(2).equals(observation.variationId())
            || "Другое упражнение".equals(command.reason()) || "Другой вариант".equals(command.reason());
    }

    /** Отсекает устаревшие команды до обращения к сети и после конкурентной записи. */
    static void requireOpen(ModerationReviewCaseEntity review, DecisionRequest command) {
        if (!"OPEN".equals(review.getState()) || review.getVersion() != command.caseVersion()) {
            throw new ReviewException("case_conflict");
        }
    }
}
