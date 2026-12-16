package io.github.returnaction.fitness.videoproof.review.scheduler;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEventData;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.review.configuration.ReviewDeliveryProperties;
import io.github.returnaction.fitness.videoproof.review.repository.projection.ReviewEventRow;
import io.github.returnaction.fitness.videoproof.review.service.ReviewOutbox;
import io.grpc.StatusRuntimeException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Передаёт факты Challenge после фиксации в Video Proof. Повтор начинает с первой неподтверждённой строки. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ReviewDeliveryJob {
    private final ReviewOutbox reviewOutbox;
    private final ChallengeAccessClient challengeAccessClient;
    private final ReviewDeliveryProperties reviewDeliveryProperties;

    /** Проходит очередь по порядку, не отправляя один и тот же RETRY дважды за проход. */
    @Scheduled(fixedDelayString = "${video-proof.challenge.review-delivery.fixed-delay}")
    public void deliver() {
        int limit = reviewDeliveryProperties.batchSize();
        ReviewEventRow cursor = null;
        List<ReviewEventRow> batch;
        do {
            batch = reviewOutbox.pending(cursor, limit);
            if (batch.isEmpty()) {
                return;
            }
            cursor = batch.getLast();
            try {
                deliverBatch(batch);
            } catch (StatusRuntimeException failure) {
                log.warn("Доставка событий в Challenge приостановлена status={}", failure.getStatus().getCode());
                return;
            }
        } while (batch.size() == limit);
    }

    /** Неизвестный, отсутствующий или неоднозначный результат не подтверждает доставку. */
    private void deliverBatch(List<ReviewEventRow> batch) {
        DeliverBatchRequest.Builder request = DeliverBatchRequest.newBuilder();
        for (ReviewEventRow row : batch) {
            try {
                request.addEvents(event(row));
            } catch (InvalidProtocolBufferException failure) {
                log.error("Не удалось прочитать событие Video Proof event_id={}", row.getEventId());
            }
        }
        if (request.getEventsCount() == 0) {
            return;
        }
        DeliverBatchResponse response = challengeAccessClient.deliverBatch(request.build());
        Map<String, DeliveryStatus> statuses = new HashMap<>();
        for (DeliveryResult result : response.getResultsList()) {
            statuses.merge(result.getEventId(), result.getStatus(), (first, second) -> DeliveryStatus.RETRY);
        }
        List<UUID> accepted = request.getEventsList().stream()
            .map(ReviewEvent::getEventId)
            .filter(id -> statuses.get(id) == DeliveryStatus.ACCEPTED)
            .map(UUID::fromString)
            .toList();
        if (!accepted.isEmpty()) {
            reviewOutbox.acknowledge(accepted);
        }
        if (accepted.size() != request.getEventsCount()) {
            log.warn("Challenge подтвердил часть событий sent={} accepted={}", request.getEventsCount(), accepted.size());
        }
    }

    /** Восстанавливает Protobuf v1 только из неизменных данных Outbox, включая время исходного факта. */
    private static ReviewEvent event(ReviewEventRow row) throws InvalidProtocolBufferException {
        ReviewEventData.Builder data = ReviewEventData.newBuilder();
        switch (row.getEventType()) {
            case "video.ready" -> JsonFormat.parser().merge(row.getPayload(), data.getVideoReadyBuilder());
            case "video.upload_failed" -> JsonFormat.parser().merge(row.getPayload(), data.getVideoUploadFailedBuilder());
            default -> throw new InvalidProtocolBufferException("Неизвестный тип события");
        }
        return ReviewEvent.newBuilder()
            .setEventId(row.getEventId().toString())
            .setEventType(row.getEventType())
            .setSchemaVersion(row.getSchemaVersion())
            .setOccurredAt(Timestamp.newBuilder()
                .setSeconds(row.getCreatedAt().getEpochSecond())
                .setNanos(row.getCreatedAt().getNano()))
            .setProducer("video-proof")
            .setCorrelationId(row.getAggregateId().toString())
            .setData(data)
            .build();
    }
}
