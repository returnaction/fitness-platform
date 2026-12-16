package io.github.returnaction.fitness.videoproof.analysis.grpc;

import static io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus.ACTIVE;
import static io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus.INACTIVE;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.videoproof.analysis.repository.AnalysisAssetRepository;
import io.github.returnaction.fitness.videoproof.analysis.repository.projection.AnalysisAssetRow;
import io.github.returnaction.fitness.videoproof.analysis.workspace.AnalysisWorkspace;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Отличает отказ, неподтверждённый допуск и ручную проверку без обращения к хранилищу. */
@ExtendWith(MockitoExtension.class)
class VideoProofAnalysisGrpcServiceTest {
    private static final UUID SUBMISSION = UUID.randomUUID();
    private static final UUID ASSET = UUID.randomUUID();
    private static final CountPushUpsRequest REQUEST = CountPushUpsRequest.newBuilder()
        .setSubmissionId(SUBMISSION.toString()).setAssetId(ASSET.toString()).setAssetGeneration(1)
        .setAdmissionId(UUID.randomUUID().toString()).setAdmissionVersion(3).build();

    @Mock AnalysisAssetRepository analysisAssetRepo;
    @Mock AnalysisAssetRow asset;
    @Mock ChallengeAccessClient challengeAccessClient;
    @Mock AnalysisWorkspace analysisWorkspace;
    @Mock StreamObserver<CountPushUpsResponse> observer;

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void rejectsMalformedInputBeforeLookup(CountPushUpsRequest request) {
        service(true).countPushUps(request, observer);
        rejected(Status.Code.INVALID_ARGUMENT);
        verifyNoInteractions(analysisAssetRepo, challengeAccessClient);
    }

    private static Stream<CountPushUpsRequest> invalidRequests() {
        return Stream.of(
            REQUEST.toBuilder().clearSubmissionId().build(),
            REQUEST.toBuilder().setAssetId("1-1-1-1-1").build(),
            REQUEST.toBuilder().setAdmissionId("bad").build(),
            REQUEST.toBuilder().clearAssetGeneration().build(),
            REQUEST.toBuilder().setAssetGeneration(2).build(),
            REQUEST.toBuilder().clearAdmissionVersion().build(),
            REQUEST.toBuilder().setAdmissionVersion(-1).build()
        );
    }

    @Test
    void disabledAnalysisStillRequiresConfirmation() {
        storedAsset();
        when(challengeAccessClient.checkReviewAdmission(any())).thenReturn(admission(ACTIVE, 3));
        service(false).countPushUps(REQUEST, observer);
        verify(challengeAccessClient).checkReviewAdmission(any());
        verify(observer).onNext(argThat(CountPushUpsResponse::hasNoEstimate));
        verify(observer).onCompleted();
        verifyNoMoreInteractions(observer);
        verifyNoInteractions(analysisWorkspace);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void revokedAdmissionTakesPrecedenceOverMode(boolean enabled) {
        storedAsset();
        when(challengeAccessClient.checkReviewAdmission(any())).thenReturn(admission(INACTIVE, 4));
        service(enabled).countPushUps(REQUEST, observer);
        rejected(Status.Code.FAILED_PRECONDITION);
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,4", "INACTIVE,0", "REVIEW_ADMISSION_STATUS_UNSPECIFIED,3"})
    void ambiguousAnswerIsNotARevocationOrAccess(ReviewAdmissionStatus status, long version) {
        storedAsset();
        when(challengeAccessClient.checkReviewAdmission(any())).thenReturn(admission(status, version));
        service(true).countPushUps(REQUEST, observer);
        rejected(Status.Code.UNAVAILABLE);
    }

    @Test
    void lostAdmissionResponseCannotOpenManualReview() {
        storedAsset();
        when(challengeAccessClient.checkReviewAdmission(any())).thenThrow(Status.DEADLINE_EXCEEDED.asRuntimeException());
        service(true).countPushUps(REQUEST, observer);
        rejected(Status.Code.UNAVAILABLE);
    }

    private void storedAsset() {
        when(analysisAssetRepo.findPushUps(SUBMISSION, ASSET)).thenReturn(Optional.of(asset));
        when(asset.getTaskId()).thenReturn(UUID.randomUUID());
    }

    private CheckReviewAdmissionResponse admission(ReviewAdmissionStatus status, long version) {
        return CheckReviewAdmissionResponse.newBuilder().setStatus(status).setAdmissionVersion(version).build();
    }

    private VideoProofAnalysisGrpcService service(boolean enabled) {
        return new VideoProofAnalysisGrpcService(
            analysisAssetRepo,
            challengeAccessClient,
            analysisWorkspace,
            enabled
        );
    }

    private void rejected(Status.Code code) {
        verify(observer).onError(argThat(failure -> Status.fromThrowable(failure).getCode() == code));
        verifyNoMoreInteractions(observer);
        verifyNoInteractions(analysisWorkspace);
    }
}
