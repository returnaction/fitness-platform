package io.github.returnaction.fitness.challenge.review.scheduler;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Timestamp;
import com.google.protobuf.util.JsonFormat;
import io.github.returnaction.fitness.challenge.review.client.ModerationDeliveryClient;
import io.github.returnaction.fitness.challenge.review.repository.ReviewOutboxRepository;
import io.github.returnaction.fitness.challenge.review.repository.projection.ReviewEventRow;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEventData;
import io.grpc.StatusRuntimeException;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

/** Отправляет допуски и отзывы по одному. RETRY не задерживает следующую запись. */
@Slf4j
@RequiredArgsConstructor
public class ReviewDeliveryJob {

    private final ReviewOutboxRepository reviewOutboxRepo;
    private final ModerationDeliveryClient moderationDeliveryClient;
    private final Clock clock;

    /** Повтор начинает с первой неподтверждённой строки только после задержки между проходами. */
    @Scheduled(fixedDelayString = "${challenge.review-delivery.fixed-delay}", scheduler = "reviewDeliveryScheduler")
    public void deliver() {
        Instant through = clock.instant();
        Instant afterTime = null;
        UUID afterId = null;
        while (!Thread.currentThread().isInterrupted()) {
            Optional<ReviewEventRow> next = reviewOutboxRepo.next(afterTime, afterId, through);
            if (next.isEmpty()) {
                return;
            }
            ReviewEventRow row = next.get();
            afterTime = row.getCreatedAt();
            afterId = row.getEventId();
            try {
                deliverOne(event(row));
            } catch (StatusRuntimeException failure) {
                log.warn("Доставка в Moderation отложена event_id={} status={}", afterId, failure.getStatus().getCode());
            } catch (InvalidProtocolBufferException failure) {
                log.error("Не удалось прочитать событие допуска event_id={}", afterId);
            }
        }
    }

    /** Неизвестный, отсутствующий или неоднозначный ответ не подтверждает доставку. */
    private void deliverOne(ReviewEvent event) {
        DeliverBatchResponse response = moderationDeliveryClient.deliver(
            DeliverBatchRequest.newBuilder().addEvents(event).build());
        if (response.getResultsCount() == 1 && event.getEventId().equals(response.getResults(0).getEventId())
            && response.getResults(0).getStatus() == DeliveryStatus.ACCEPTED) {
            reviewOutboxRepo.acknowledge(UUID.fromString(event.getEventId()));
        } else {
            log.warn("Moderation не подтвердила событие event_id={}", event.getEventId());
        }
    }

    /** Восстанавливает Protobuf v1 с исходным временем события, в том числе при повторе. */
    private static ReviewEvent event(ReviewEventRow row) throws InvalidProtocolBufferException {
        ReviewEventData.Builder data = ReviewEventData.newBuilder();
        switch (row.getEventType()) {
            case "proof.review_admitted" ->
                JsonFormat.parser().merge(row.getPayload(), data.getProofReviewAdmittedBuilder());
            case "proof.review_admission_revoked" ->
                JsonFormat.parser().merge(row.getPayload(), data.getProofReviewAdmissionRevokedBuilder());
            default -> throw new InvalidProtocolBufferException("Неизвестный тип события");
        }
        return ReviewEvent.newBuilder()
            .setEventId(row.getEventId().toString())
            .setEventType(row.getEventType())
            .setSchemaVersion(row.getSchemaVersion())
            .setOccurredAt(Timestamp.newBuilder()
                .setSeconds(row.getCreatedAt().getEpochSecond())
                .setNanos(row.getCreatedAt().getNano()))
            .setProducer("challenge")
            .setCorrelationId(row.getAggregateId().toString())
            .setData(data)
            .build();
    }
}
