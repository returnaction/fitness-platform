package io.github.returnaction.fitness.moderation.review.service;

import io.github.returnaction.fitness.moderation.review.dto.Assessment;
import io.github.returnaction.fitness.moderation.review.dto.ReviewDetail;
import io.github.returnaction.fitness.moderation.review.dto.ReviewPage;
import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import io.github.returnaction.fitness.moderation.review.exception.ReviewException;
import io.github.returnaction.fitness.moderation.review.repository.ReviewCaseRepository;
import io.github.returnaction.fitness.moderation.review.repository.ReviewCaseRepository.QueueRow;
import io.github.returnaction.fitness.moderation.shared.grpc.ReviewClients;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Показывает очередь без назначения и проверяет допуск перед чтением задания. */
@Service
@RequiredArgsConstructor
public class ReviewService {
    private final ReviewCaseRepository reviewCaseRepo;
    private final ReviewClients reviewClients;
    private final ObjectMapper objectMapper;

    /** Читает страницу одним запросом, включая цель, без вызова деталей на каждую строку. */
    public ReviewPage list(int limit, String cursor) {
        Position after = Position.parse(cursor);
        List<QueueRow> rows = reviewCaseRepo.page(after.time(), after.id(), limit + 1);
        List<ReviewPage.Item> items = rows.stream().limit(limit)
            .map(row -> new ReviewPage.Item(row.getId(), "OPEN", row.getVersion(), row.getAiStatus(),
                row.getCreatedAt(), row.getExerciseName(), row.getVariationName(), objectMapper.readTree(row.getTarget())))
            .toList();
        return new ReviewPage(items, rows.size() > limit ? Position.encode(items.getLast()) : null);
    }

    /** Снова проверяет OPEN после сетевого ожидания. Открытие не меняет версию. */
    public ReviewDetail get(UUID id) {
        ModerationReviewCaseEntity review = find(id);
        if (!"OPEN".equals(review.getState()) || !active(review) || !reviewCaseRepo.existsByIdAndState(id, "OPEN")) {
            throw new ReviewException("case_not_found");
        }
        Assessment ai = review.getAiCount() == null ? null
            : new Assessment(null, null, review.getAiCount().longValue(), "REP", null);
        return new ReviewDetail(id, review.getState(), review.getVersion(),
            new ReviewDetail.Asset(review.getAssetId(), review.getAssetGeneration()),
            objectMapper.readTree(review.getTaskSnapshot()), review.getAiStatus(), ai);
    }

    /** Загружает привязки для проверки без блокировки на время внешнего вызова. */
    ModerationReviewCaseEntity find(UUID id) {
        return reviewCaseRepo.findById(id).orElseThrow(() -> new ReviewException("case_not_found"));
    }

    /** Проверяет версию у владельца допуска без сведений о модераторе. */
    public boolean active(ModerationReviewCaseEntity review) {
        return reviewClients.active(review.getAdmissionId(), review.getAdmissionVersion(),
            review.getSubmissionId(), review.getTaskId());
    }

    /** Курсор содержит точное время PostgreSQL в микросекундах и UUID. */
    private record Position(Instant time, UUID id) {
        /** Декодирует границу страницы, в том числе после удаления строки из очереди. */
        static Position parse(String cursor) {
            if (cursor == null) {
                return new Position(null, null);
            }
            try {
                byte[] bytes = Base64.getUrlDecoder().decode(cursor);
                if (bytes.length == 24) {
                    ByteBuffer data = ByteBuffer.wrap(bytes);
                    long micros = data.getLong();
                    if (micros > 0) {
                        return new Position(Instant.ofEpochSecond(micros / 1_000_000, micros % 1_000_000 * 1000),
                            new UUID(data.getLong(), data.getLong()));
                    }
                }
            } catch (IllegalArgumentException invalid) {
                throw new ReviewException("invalid_cursor");
            }
            throw new ReviewException("invalid_cursor");
        }

        /** Упаковывает оба ключа сортировки без разделителей URL. */
        static String encode(ReviewPage.Item last) {
            long micros = last.createdAt().getEpochSecond() * 1_000_000 + last.createdAt().getNano() / 1000;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(24)
                .putLong(micros).putLong(last.caseId().getMostSignificantBits())
                .putLong(last.caseId().getLeastSignificantBits()).array());
        }
    }
}
