package io.github.returnaction.fitness.challenge.review.grpc;

import io.github.returnaction.fitness.challenge.review.dto.VideoFact;
import io.github.returnaction.fitness.challenge.review.service.VideoEventService;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Подтверждает каждое сообщение Video Proof независимо после возврата из транзакционного метода. */
@Slf4j
@Component
@RequiredArgsConstructor
public class VideoReviewEventsGrpcService extends VideoReviewEventsGrpc.VideoReviewEventsImplBase {

    private final VideoEventService videoEventService;

    /** До первой записи проверяет, что ответ можно однозначно связать с событиями всей пачки. */
    @Override
    public void deliverBatch(DeliverBatchRequest request, StreamObserver<DeliverBatchResponse> observer) {
        if (!hasDistinctIds(request)) {
            observer.onError(Status.INVALID_ARGUMENT.asRuntimeException());
            return;
        }
        DeliverBatchResponse.Builder response = DeliverBatchResponse.newBuilder();
        for (ReviewEvent event : request.getEventsList()) {
            DeliveryResult.Builder result = DeliveryResult.newBuilder().setEventId(event.getEventId());
            try {
                videoEventService.accept(event);
                result.setStatus(DeliveryStatus.ACCEPTED);
            } catch (RuntimeException failure) {
                log.warn("Video review delivery deferred, event_id={}, error_type={}",
                    event.getEventId(), failure.getClass().getName());
                result.setStatus(DeliveryStatus.RETRY);
            }
            response.addResults(result);
        }
        observer.onNext(response.build());
        observer.onCompleted();
    }

    /** Пустая пачка, неверный UUID или одинаковые ID нарушают контракт DeliverBatch. */
    private static boolean hasDistinctIds(DeliverBatchRequest request) {
        Set<UUID> ids = new HashSet<>();
        try {
            for (ReviewEvent event : request.getEventsList()) {
                if (!ids.add(VideoFact.uuid(event.getEventId()))) {
                    return false;
                }
            }
        } catch (IllegalArgumentException invalidId) {
            return false;
        }
        return !ids.isEmpty();
    }
}
