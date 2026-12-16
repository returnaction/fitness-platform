package io.github.returnaction.fitness.videoproof.analysis.grpc;

import com.google.protobuf.Empty;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.VideoProofAnalysisGrpc;
import io.github.returnaction.fitness.videoproof.analysis.repository.AnalysisAssetRepository;
import io.github.returnaction.fitness.videoproof.analysis.repository.projection.AnalysisAssetRow;
import io.github.returnaction.fitness.videoproof.analysis.workspace.AnalysisWorkspace;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Проверяет право на анализ конкретной отправки при каждом вызове Moderation. */
@Slf4j
@Component
public class VideoProofAnalysisGrpcService extends VideoProofAnalysisGrpc.VideoProofAnalysisImplBase {

    private final AnalysisAssetRepository analysisAssetRepo;
    private final ChallengeAccessClient challengeAccessClient;
    private final AnalysisWorkspace analysisWorkspace;
    private final boolean enabled;

    public VideoProofAnalysisGrpcService(AnalysisAssetRepository analysisAssetRepo,
                                         ChallengeAccessClient challengeAccessClient,
                                         AnalysisWorkspace analysisWorkspace,
                                         @Value("${video-proof.ai-analysis.enabled}") boolean enabled) {
        this.analysisAssetRepo = analysisAssetRepo;
        this.challengeAccessClient = challengeAccessClient;
        this.analysisWorkspace = analysisWorkspace;
        this.enabled = enabled;
    }

    /** При неизвестном допуске или занятом анализаторе оставляет событие для повторной доставки. */
    @Override
    public void countPushUps(CountPushUpsRequest request, StreamObserver<CountPushUpsResponse> observer) {
        CountPushUpsResponse response;
        try {
            response = count(request);
        } catch (StatusRuntimeException rejected) {
            observer.onError(rejected);
            return;
        } catch (RuntimeException unavailable) {
            log.warn("CountPushUps unavailable, error_type={}", unavailable.getClass().getName());
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
            return;
        }
        observer.onNext(response);
        observer.onCompleted();
    }

    /** В 031 у отправки единственный MP4 поколения 1. Даже без подсказки проверяем доступ. */
    private CountPushUpsResponse count(CountPushUpsRequest request) {
        if (request.getAssetGeneration() != 1 || request.getAdmissionVersion() < 1) {
            throw Status.INVALID_ARGUMENT.asRuntimeException();
        }
        UUID submissionId = uuid(request.getSubmissionId());
        UUID assetId = uuid(request.getAssetId());
        UUID admissionId = uuid(request.getAdmissionId());
        AnalysisAssetRow asset = analysisAssetRepo.findPushUps(submissionId, assetId)
            .orElseThrow(() -> Status.INVALID_ARGUMENT.asRuntimeException());
        CheckReviewAdmissionRequest check = CheckReviewAdmissionRequest.newBuilder()
            .setRequestId(UUID.randomUUID().toString())
            .setAdmissionId(admissionId.toString())
            .setAdmissionVersion(request.getAdmissionVersion())
            .setSubmissionId(submissionId.toString())
            .setTaskId(asset.getTaskId().toString())
            .build();
        requireActiveAdmission(check);
        if (!enabled) {
            return CountPushUpsResponse.newBuilder().setNoEstimate(Empty.getDefaultInstance()).build();
        }
        return analysisWorkspace.count(asset.playbackAsset());
    }

    /** Только явный INACTIVE завершает событие без карточки, в том числе при отзыве более новой версией. */
    private void requireActiveAdmission(CheckReviewAdmissionRequest check) {
        CheckReviewAdmissionResponse admission;
        try {
            admission = challengeAccessClient.checkReviewAdmission(check);
        } catch (StatusRuntimeException failure) {
            log.warn("CheckReviewAdmission failed, status={}", failure.getStatus().getCode());
            throw Status.UNAVAILABLE.asRuntimeException();
        }
        if (admission.getStatus() == ReviewAdmissionStatus.INACTIVE && admission.getAdmissionVersion() > 0) {
            throw Status.FAILED_PRECONDITION.asRuntimeException();
        }
        if (admission.getStatus() != ReviewAdmissionStatus.ACTIVE
                || admission.getAdmissionVersion() != check.getAdmissionVersion()) {
            throw Status.UNAVAILABLE.asRuntimeException();
        }
    }

    /** Отклоняет в том числе сокращённые группы цифр, которые UUID.fromString дополняет нулями. */
    private static UUID uuid(String value) {
        UUID parsed;
        try {
            parsed = UUID.fromString(value);
        } catch (IllegalArgumentException malformed) {
            throw Status.INVALID_ARGUMENT.asRuntimeException();
        }
        if (!parsed.toString().equalsIgnoreCase(value)) {
            throw Status.INVALID_ARGUMENT.asRuntimeException();
        }
        return parsed;
    }
}
