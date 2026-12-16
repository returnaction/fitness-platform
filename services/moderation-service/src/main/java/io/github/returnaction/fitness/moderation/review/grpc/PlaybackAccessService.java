package io.github.returnaction.fitness.moderation.review.grpc;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessRequest;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessResponse;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.ModerationPlaybackAccessGrpc;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackDenialCode;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.PlaybackGrant;
import io.github.returnaction.fitness.moderation.review.entity.ModerationReviewCaseEntity;
import io.github.returnaction.fitness.moderation.review.repository.ReviewCaseRepository;
import io.github.returnaction.fitness.moderation.review.service.ReviewService;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Разрешает Video Proof выдать ссылку только для текущей открытой карточки. */
@Component
@RequiredArgsConstructor
public class PlaybackAccessService extends ModerationPlaybackAccessGrpc.ModerationPlaybackAccessImplBase {
    private final ReviewCaseRepository reviewCaseRepo;
    private final ReviewService reviewService;
    private final Clock clock;

    /** Не заменяет недоступность Challenge положительным или отрицательным ответом. */
    @Override
    public void checkPlaybackAccess(CheckPlaybackAccessRequest request,
                                    StreamObserver<CheckPlaybackAccessResponse> observer) {
        try {
            for (String id : List.of(request.getRequestId(), request.getSubjectUserId(), request.getSessionId(),
                    request.getCaseId(), request.getAssetId())) {
                if (!UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                    throw new IllegalArgumentException();
                }
            }
            if (request.getAssetGeneration() != 1) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException invalid) {
            observer.onError(Status.INVALID_ARGUMENT.asRuntimeException());
            return;
        }
        CheckPlaybackAccessResponse response;
        try {
            response = check(request);
        } catch (RuntimeException unavailable) {
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
            return;
        }
        observer.onNext(response);
        observer.onCompleted();
    }

    /** Сверяет файл до обращения к Challenge и повторно читает состояние после него. */
    private CheckPlaybackAccessResponse check(CheckPlaybackAccessRequest request) {
        UUID id = UUID.fromString(request.getCaseId());
        ModerationReviewCaseEntity review = reviewCaseRepo.findById(id).orElse(null);
        CheckPlaybackAccessResponse.Builder response = CheckPlaybackAccessResponse.newBuilder();
        if (review == null || !"OPEN".equals(review.getState())) {
            return response.setDeny(PlaybackDenialCode.CASE_CLOSED).build();
        }
        if (!review.getAssetId().equals(UUID.fromString(request.getAssetId()))
                || review.getAssetGeneration() != request.getAssetGeneration()) {
            return response.setDeny(PlaybackDenialCode.ASSET_MISMATCH).build();
        }
        if (!reviewService.active(review)) {
            return response.setDeny(PlaybackDenialCode.ADMISSION_INACTIVE).build();
        }
        if (!reviewCaseRepo.existsByIdAndState(id, "OPEN")) {
            return response.setDeny(PlaybackDenialCode.CASE_CLOSED).build();
        }
        Instant now = clock.instant();
        return response.setAllow(PlaybackGrant.newBuilder()
            .setCaseId(id.toString()).setSubmissionId(review.getSubmissionId().toString())
            .setAssetId(review.getAssetId().toString()).setAssetGeneration(review.getAssetGeneration())
            .setAdmissionId(review.getAdmissionId().toString()).setAdmissionVersion(review.getAdmissionVersion())
            .setCheckedAt(Timestamp.newBuilder().setSeconds(now.getEpochSecond()).setNanos(now.getNano()))).build();
    }
}
