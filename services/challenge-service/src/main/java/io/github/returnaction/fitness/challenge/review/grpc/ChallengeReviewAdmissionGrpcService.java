package io.github.returnaction.fitness.challenge.review.grpc;

import io.github.returnaction.fitness.challenge.review.dto.VideoFact;
import io.github.returnaction.fitness.challenge.review.service.ReviewAdmissionService;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ChallengeReviewAdmissionGrpc;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** Отвечает Video Proof и Moderation без выдачи файла и персональных данных. */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeReviewAdmissionGrpcService extends ChallengeReviewAdmissionGrpc.ChallengeReviewAdmissionImplBase {

    private final ReviewAdmissionService reviewAdmissionService;

    /** Неизвестный контекст или сбой БД оставляет запрос без подтверждения допуска. */
    @Override
    public void checkReviewAdmission(CheckReviewAdmissionRequest request,
                                     StreamObserver<CheckReviewAdmissionResponse> observer) {
        UUID admissionId;
        UUID submissionId;
        UUID taskId;
        try {
            VideoFact.uuid(request.getRequestId());
            admissionId = VideoFact.uuid(request.getAdmissionId());
            submissionId = VideoFact.uuid(request.getSubmissionId());
            taskId = VideoFact.uuid(request.getTaskId());
        } catch (IllegalArgumentException invalidId) {
            observer.onError(Status.INVALID_ARGUMENT.asRuntimeException());
            return;
        }
        if (request.getAdmissionVersion() < 1) {
            observer.onError(Status.INVALID_ARGUMENT.asRuntimeException());
            return;
        }
        Optional<CheckReviewAdmissionResponse> response;
        try {
            response = reviewAdmissionService.check(admissionId, request.getAdmissionVersion(), submissionId, taskId);
        } catch (RuntimeException failure) {
            log.warn("CheckReviewAdmission unavailable, error_type={}", failure.getClass().getName());
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
            return;
        }
        if (response.isEmpty()) {
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
            return;
        }
        observer.onNext(response.get());
        observer.onCompleted();
    }
}
