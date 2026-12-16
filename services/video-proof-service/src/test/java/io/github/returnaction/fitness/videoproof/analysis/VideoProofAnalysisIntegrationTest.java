package io.github.returnaction.fitness.videoproof.analysis;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.pendingJob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;

import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.PushUpEstimate;
import io.github.returnaction.fitness.videoproof.analysis.grpc.VideoProofAnalysisGrpcService;
import io.github.returnaction.fitness.videoproof.analysis.workspace.AnalysisWorkspace;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.playback.repository.PlaybackAssetRepository;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет связь со снимком 029 и файлом 031 на PostgreSQL до вызова внешних зависимостей. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(properties = "video-proof.ai-analysis.enabled=true")
class VideoProofAnalysisIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProcessingJobTransactions processingJobTransactions;
    @Autowired private VideoProofAnalysisGrpcService videoProofAnalysisGrpcService;
    @MockitoBean private ChallengeAccessClient challengeAccessClient;
    @MockitoBean private AnalysisWorkspace analysisWorkspace;

    private final PlaybackAsset playback = new PlaybackAsset("key", "accepted-version", 1000, "ab".repeat(32), 3000);

    @Test
    void playbackUsesAcceptedVersionForAnyExerciseOnlyWithinGrant(@Autowired PlaybackAssetRepository playbackAssetRepo)
            throws InvalidProtocolBufferException {
        CountPushUpsRequest request = ready(6, 12);
        UUID assetId = UUID.fromString(request.getAssetId());
        UUID submissionId = UUID.fromString(request.getSubmissionId());
        assertThat(playbackAssetRepo.findAccepted(assetId, submissionId)).contains(playback);
        assertThat(playbackAssetRepo.findAccepted(assetId, UUID.randomUUID())).isEmpty();
        assertThat(playbackAssetRepo.findAccepted(UUID.randomUUID(), submissionId)).isEmpty();
    }

    @Test
    void retryAfterBusyRechecksAdmissionAndUsesExactAcceptedVersion() throws InvalidProtocolBufferException {
        CountPushUpsRequest request = ready(2, 2);
        UUID taskId = jdbc.queryForObject("select task_id from video_submissions where id = ?",
            UUID.class, UUID.fromString(request.getSubmissionId()));
        when(challengeAccessClient.checkReviewAdmission(any())).thenAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            CheckReviewAdmissionRequest check = call.getArgument(0);
            assertThat(check.getSubmissionId()).isEqualTo(request.getSubmissionId());
            assertThat(check.getTaskId()).isEqualTo(taskId.toString());
            assertThat(check.getAdmissionId()).isEqualTo(request.getAdmissionId());
            assertThat(check.getAdmissionVersion()).isEqualTo(request.getAdmissionVersion());
            assertThat(UUID.fromString(check.getRequestId())).isNotNull();
            return CheckReviewAdmissionResponse.newBuilder().setStatus(ReviewAdmissionStatus.ACTIVE)
                .setAdmissionVersion(request.getAdmissionVersion()).build();
        });
        CountPushUpsResponse estimate = CountPushUpsResponse.newBuilder()
            .setOk(PushUpEstimate.newBuilder().setCounterVersion("v1").addAllCandidateCounts(List.of(0, 0, 1)))
            .build();
        when(analysisWorkspace.count(playback))
            .thenThrow(Status.RESOURCE_EXHAUSTED.asRuntimeException())
            .thenAnswer(call -> {
                assertThat(isActualTransactionActive()).isFalse();
                return estimate;
            });

        StreamObserver<CountPushUpsResponse> first = mock();
        videoProofAnalysisGrpcService.countPushUps(request, first);
        verify(first).onError(argThat(error -> Status.fromThrowable(error).getCode() == Status.Code.RESOURCE_EXHAUSTED));
        verifyNoMoreInteractions(first);
        StreamObserver<CountPushUpsResponse> retry = mock();
        videoProofAnalysisGrpcService.countPushUps(request, retry);
        verify(retry).onNext(estimate);
        verify(retry).onCompleted();
        verifyNoMoreInteractions(retry);
        verify(challengeAccessClient, times(2)).checkReviewAdmission(any());
        verify(analysisWorkspace, times(2)).count(playback);
    }

    @Test
    void rejectsAnotherSubmissionsAsset() throws InvalidProtocolBufferException {
        CountPushUpsRequest first = ready(2, 2);
        CountPushUpsRequest second = ready(2, 2);
        rejectBeforeAdmission(first.toBuilder().setAssetId(second.getAssetId()).build());
    }

    @ParameterizedTest
    @CsvSource({"2,3", "6,2", "6,12"})
    void rejectsOtherExercisesAndVariationsEvenWithSameName(int exerciseId, int variationId)
            throws InvalidProtocolBufferException {
        rejectBeforeAdmission(ready(exerciseId, variationId));
    }

    private void rejectBeforeAdmission(CountPushUpsRequest request) {
        StreamObserver<CountPushUpsResponse> observer = mock();
        videoProofAnalysisGrpcService.countPushUps(request, observer);
        verify(observer).onError(argThat(error -> Status.fromThrowable(error).getCode() == Status.Code.INVALID_ARGUMENT));
        verifyNoMoreInteractions(observer);
        verifyNoInteractions(challengeAccessClient, analysisWorkspace);
    }

    /** Сериализует снимок как в разрешении 029 и принимает MP4 штатной транзакцией сборки. */
    private CountPushUpsRequest ready(int exerciseId, int variationId) throws InvalidProtocolBufferException {
        UUID submission = UUID.randomUUID();
        UUID job = pendingJob(jdbc, UUID.randomUUID(), submission);
        ProofTaskSnapshot snapshot = ProofTaskSnapshot.newBuilder().setExerciseId(exerciseId)
            .setVariationId(variationId).setExerciseName("Отжимания").setVariationName("Обычные").build();
        jdbc.update("update video_submissions set task_snapshot = cast(? as jsonb) where id = ?",
            JsonFormat.printer().print(snapshot), submission);
        processingJobTransactions.succeed(processingJobTransactions.claim(job).orElseThrow(), playback);
        UUID asset = jdbc.queryForObject("select id from video_assets where submission_id = ?", UUID.class, submission);
        return CountPushUpsRequest.newBuilder().setSubmissionId(submission.toString())
            .setAssetId(asset.toString()).setAssetGeneration(1)
            .setAdmissionId(UUID.randomUUID().toString()).setAdmissionVersion(3).build();
    }
}
