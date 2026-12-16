package io.github.returnaction.fitness.moderation.admission;

import static io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus.ACCEPTED;
import static io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus.RETRY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.protobuf.Empty;
import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.PushUpEstimate;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ProofReviewAdmissionRevoked;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ProofReviewAdmitted;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEventData;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskSnapshot;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskTarget;
import io.github.returnaction.fitness.moderation.PostgresIntegrationTest;
import io.github.returnaction.fitness.moderation.admission.grpc.VideoReviewEventsGrpcService;
import io.github.returnaction.fitness.moderation.admission.service.AdmissionService;
import io.github.returnaction.fitness.moderation.admission.service.AdmissionTransactions;
import io.github.returnaction.fitness.moderation.shared.grpc.ReviewClients;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Проверяет два коротких транзакционных шага допуска, повторы и гонки на PostgreSQL. */
class AdmissionIntegrationTest extends PostgresIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private VideoReviewEventsGrpcService videoReviewEventsGrpcService;
    @Autowired private AdmissionTransactions admissionTransactions;
    @Autowired private ReviewClients reviewClients;

    @BeforeEach
    void prepare() {
        jdbc.execute("TRUNCATE moderation_inbox, moderation_admission_guards, moderation_review_cases, "
            + "moderation_review_decisions, moderation_audit");
        when(reviewClients.active(any(), anyLong(), any(), any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return true;
        });
    }

    @Test
    void successfulAnalysisOpensOneCaseAndKeepsNumericTargetEvenWhenResponseIsLost() {
        ReviewEvent event = admitted();
        ProofReviewAdmitted data = event.getData().getProofReviewAdmitted();
        when(reviewClients.count(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(invocation.getArgument(0, CountPushUpsRequest.class)).isEqualTo(CountPushUpsRequest.newBuilder()
                .setSubmissionId(data.getSubmissionId()).setAssetId(data.getAssetId()).setAssetGeneration(1)
                .setAdmissionId(data.getAdmissionId()).setAdmissionVersion(1).build());
            return counted(0, 0, 1);
        });
        assertThat(deliver(event)).containsExactly(ACCEPTED);
        assertThat(deliver(event, anotherId(event))).containsExactly(ACCEPTED, ACCEPTED);
        verify(reviewClients).count(any());
        assertThat(number("""
            SELECT count(*) FROM moderation_review_cases
             WHERE state = 'OPEN' AND version = 1 AND ai_status = 'SUCCESS' AND ai_count = 0
               AND candidate_counts IS NULL AND counter_version = 'v1'
               AND task_snapshot->'target'->'value' = '30'::jsonb
            """)).isOne();
        assertThat(number("SELECT count(*) FROM moderation_audit WHERE action = 'CASE_OPENED'")).isOne();
        assertThat(inbox()).isEqualTo(2);
    }

    @Test
    void partialBatchRecoveryKeepsDisabledMissAndUnsupportedDistinct() {
        ReviewEvent first = admitted();
        ReviewEvent second = admitted();
        ReviewEvent third = admitted();
        ProofReviewAdmitted original = third.getData().getProofReviewAdmitted();
        ReviewEvent unsupported = change(third, original.toBuilder()
            .setTaskSnapshot(original.getTaskSnapshot().toBuilder().setVariationId(3)));
        when(reviewClients.count(any()))
            .thenThrow(Status.RESOURCE_EXHAUSTED.asRuntimeException())
            .thenReturn(disabled())
            .thenReturn(CountPushUpsResponse.newBuilder().setNotRecognizedVersion("v2").build());

        assertThat(deliver(first, second, unsupported)).containsExactly(RETRY, ACCEPTED, ACCEPTED);
        assertThat(inbox()).isEqualTo(2);
        assertThat(cases()).isEqualTo(2);
        assertThat(deliver(first)).containsExactly(ACCEPTED);
        verify(reviewClients, times(3)).count(any());
        assertThat(jdbc.queryForList("""
            SELECT coalesce(ai_status, '-') || '/' || coalesce(counter_version, '-')
              FROM moderation_review_cases WHERE ai_count IS NULL AND candidate_counts IS NULL
            """, String.class)).containsExactlyInAnyOrder("DISABLED/-", "NOT_RECOGNIZED/v2", "-/-");
    }

    @Test
    @SuppressWarnings("deprecation") // Старый ответ v1 не подтверждает завершение анализа.
    void ambiguousAndUnavailableAnalysisNeverSpendAnAttemptOrCreateAnInboxEntry() {
        ReviewEvent event = admitted();
        when(reviewClients.count(any()))
            .thenThrow(Status.UNAVAILABLE.asRuntimeException())
            .thenThrow(Status.DEADLINE_EXCEEDED.asRuntimeException())
            .thenReturn(CountPushUpsResponse.newBuilder().setNoEstimate(Empty.getDefaultInstance()).build())
            .thenReturn(CountPushUpsResponse.getDefaultInstance())
            .thenReturn(counted(1, 2))
            .thenReturn(counted(1, 2, -1))
            .thenReturn(CountPushUpsResponse.newBuilder().setNotRecognizedVersion(" ").build())
            .thenReturn(disabled());
        when(reviewClients.active(any(), anyLong(), any(), any()))
            .thenThrow(Status.ABORTED.asRuntimeException()).thenReturn(true);
        for (int attempt = 0; attempt < 8; attempt++) {
            assertThat(deliver(event)).containsExactly(RETRY);
        }
        assertThat(timeouts()).isZero();
        assertThat(cases()).isZero();
        assertThat(inbox()).isZero();
        assertThat(deliver(event)).containsExactly(ACCEPTED);
        assertThat(cases()).isOne();
    }

    @Test
    void permissionDenialPausesOnlyCountUntilRestartWithRestoredAccess() {
        // Отдельные экземпляры имитируют перезапуск без смены БД и не меняют общий бин тестового контекста.
        AdmissionService initial = new AdmissionService(admissionTransactions, reviewClients);
        ReviewEvent first = admitted();
        ReviewEvent second = admitted();
        ReviewEvent third = admitted();
        ProofReviewAdmitted original = third.getData().getProofReviewAdmitted();
        ReviewEvent unsupported = change(third, original.toBuilder()
            .setTaskSnapshot(original.getTaskSnapshot().toBuilder().setVariationId(3)));
        when(reviewClients.count(any())).thenThrow(Status.PERMISSION_DENIED.asRuntimeException()).thenReturn(disabled());

        assertThat(initial.deliver(first)).isEqualTo(RETRY);
        assertThat(initial.deliver(first)).isEqualTo(RETRY);
        assertThat(initial.deliver(second)).isEqualTo(RETRY);
        verify(reviewClients).count(any());
        assertThat(inbox()).isZero();
        assertThat(cases()).isZero();
        assertThat(number("SELECT sum(analysis_timeouts) FROM moderation_admission_guards")).isZero();

        assertThat(initial.deliver(unsupported)).isEqualTo(ACCEPTED);
        assertThat(initial.deliver(revoked(second, 2))).isEqualTo(ACCEPTED);
        assertThat(initial.deliver(second)).isEqualTo(ACCEPTED);
        assertThat(cases()).isOne();
        verify(reviewClients).count(any());

        AdmissionService restarted = new AdmissionService(admissionTransactions, reviewClients);
        assertThat(restarted.deliver(first)).isEqualTo(ACCEPTED);
        assertThat(restarted.deliver(first)).isEqualTo(ACCEPTED);
        verify(reviewClients, times(2)).count(any());
        assertThat(cases()).isEqualTo(2);
        assertThat(inbox()).isEqualTo(4);
    }

    @Test
    void inactiveBeforeOrAfterCountIsConfirmedWithoutACase() {
        ReviewEvent first = admitted();
        ReviewEvent second = admitted();
        when(reviewClients.count(any())).thenThrow(Status.FAILED_PRECONDITION.asRuntimeException()).thenReturn(disabled());
        when(reviewClients.active(any(), anyLong(), any(), any())).thenReturn(false);
        assertThat(deliver(first, second)).containsExactly(ACCEPTED, ACCEPTED);
        assertThat(deliver(first, second)).containsExactly(ACCEPTED, ACCEPTED);
        verify(reviewClients, times(2)).count(any());
        verify(reviewClients).active(any(), anyLong(), any(), any());
        assertThat(cases()).isZero();
        assertThat(inbox()).isEqualTo(2);
    }

    @Test
    void thirdTimeoutCommitsWithAuditAndInboxAndDoesNotBlockAnotherSubmission() {
        ReviewEvent first = admitted();
        when(reviewClients.count(any())).thenThrow(Status.ABORTED.asRuntimeException());
        assertThat(deliver(first)).containsExactly(RETRY);
        assertThat(deliver(first)).containsExactly(RETRY);
        assertThat(timeouts()).isEqualTo(2);
        jdbc.execute("ALTER TABLE moderation_audit ADD CONSTRAINT test_failure CHECK (action <> 'ANALYSIS_TIMED_OUT')");
        try {
            assertThat(deliver(first)).containsExactly(RETRY);
            assertThat(timeouts()).isEqualTo(2);
            assertThat(inbox()).isZero();
        } finally {
            jdbc.execute("ALTER TABLE moderation_audit DROP CONSTRAINT test_failure");
        }

        assertThat(deliver(first)).containsExactly(ACCEPTED);
        assertThat(timeouts()).isEqualTo(3);
        assertThat(inbox()).isOne();
        assertThat(cases()).isZero();
        assertThat(deliver(first, anotherId(first))).containsExactly(ACCEPTED, ACCEPTED);
        verify(reviewClients, times(4)).count(any());
        assertThat(number("""
            SELECT count(*) FROM moderation_audit
             WHERE action = 'ANALYSIS_TIMED_OUT' AND actor_user_id IS NULL AND details = '{"version":1}'::jsonb
            """)).isOne();
        assertThat(deliver(revoked(first, 2))).containsExactly(ACCEPTED);
        assertThat(timeouts()).isZero();

        doReturn(disabled()).when(reviewClients).count(any());
        assertThat(deliver(version(first, 3), admitted())).containsExactly(ACCEPTED, ACCEPTED);
        assertThat(cases()).isEqualTo(2);
    }

    @Test
    void revocationArrivingBeforeAdmissionOrDuringItsRetryWinsOverLateAnswer() {
        ReviewEvent first = admitted();
        assertThat(deliver(revoked(first, 2), first)).containsExactly(ACCEPTED, ACCEPTED);
        verifyNoInteractions(reviewClients);

        ReviewEvent next = version(first, 3);
        when(reviewClients.count(any())).thenThrow(Status.UNAVAILABLE.asRuntimeException()).thenAnswer(invocation -> {
            assertThat(deliver(revoked(first, 4))).containsExactly(ACCEPTED);
            return counted(28, 29, 30);
        });
        assertThat(deliver(next)).containsExactly(RETRY);
        assertThat(deliver(next)).containsExactly(ACCEPTED);
        assertThat(cases()).isZero();
        assertThat(inbox()).isEqualTo(4);
        assertThat(number("SELECT highest_version FROM moderation_admission_guards")).isEqualTo(4);
    }

    @Test
    void revocationClosesThePreviousCaseEvenWhenAnIntermediateVersionIsNotDelivered() {
        ReviewEvent event = admitted();
        when(reviewClients.count(any())).thenReturn(disabled());
        assertThat(deliver(event, version(event, 3), revoked(event, 2))).containsOnly(ACCEPTED);
        assertThat(number("SELECT admission_version FROM moderation_review_cases WHERE state = 'OPEN'")).isEqualTo(3);
        assertThat(deliver(revoked(event, 4))).containsExactly(ACCEPTED);
        assertThat(number("SELECT count(*) FROM moderation_review_cases WHERE state = 'CANCELLED' AND version = 2"))
            .isEqualTo(2);
        assertThat(number("SELECT count(*) FROM moderation_audit WHERE action = 'CASE_CANCELLED'")).isEqualTo(2);
    }

    @Test
    void quarantinePreservesOriginalEventAndBothAdmissionBindings() {
        ReviewEvent first = admitted();
        ProofReviewAdmitted data = first.getData().getProofReviewAdmitted();
        ReviewEvent wrongSubmission = admitted();
        when(reviewClients.count(any())).thenReturn(disabled());
        assertThat(deliver(first)).containsExactly(ACCEPTED);
        assertThat(deliver(change(first, data.toBuilder().setAssetId(id())))).containsExactly(ACCEPTED);
        assertThat(deliver(
            change(anotherId(first), data.toBuilder().setAssetId(id())),
            change(anotherId(first), data.toBuilder().setAdmissionId(id())),
            change(wrongSubmission, wrongSubmission.getData().getProofReviewAdmitted().toBuilder()
                .setAdmissionId(data.getAdmissionId())),
            admitted().toBuilder().setProducer("video-proof").build()
        )).containsOnly(ACCEPTED);
        verify(reviewClients).count(any());
        assertThat(cases()).isOne();
        assertThat(jdbc.queryForList("""
            SELECT split_part(consumer, ':', 2) FROM moderation_inbox WHERE consumer LIKE 'quarantine:%'
            """, String.class)).containsExactlyInAnyOrder(
                "ID_CONFLICT", "VERSION_CONFLICT", "BINDING_CONFLICT", "BINDING_CONFLICT", "INVALID_EVENT");
    }

    @Test
    void twoAnalysesFinishingConcurrentlyCreateOneCase() throws Exception {
        ReviewEvent first = admitted();
        CyclicBarrier barrier = new CyclicBarrier(2);
        when(reviewClients.count(any())).thenAnswer(invocation -> {
            barrier.await(10, TimeUnit.SECONDS);
            return disabled();
        });
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<List<DeliveryStatus>> call = executor.submit(() -> deliver(first));
            assertThat(deliver(anotherId(first))).containsExactly(ACCEPTED);
            assertThat(call.get(15, TimeUnit.SECONDS)).containsExactly(ACCEPTED);
        }
        assertThat(cases()).isOne();
        assertThat(inbox()).isEqualTo(2);
    }

    @Test
    void rejectsDuplicateIdsBeforeProcessingTheBatch() {
        ReviewEvent first = admitted();
        CompletableFuture<DeliverBatchResponse> response = send(first, first);
        assertThat(response.isCompletedExceptionally()).isTrue();
        verifyNoInteractions(reviewClients);
        assertThat(inbox()).isZero();
        assertThat(number("SELECT count(*) FROM moderation_admission_guards")).isZero();
    }

    private int inbox() {
        return number("SELECT count(*) FROM moderation_inbox");
    }

    private int cases() {
        return number("SELECT count(*) FROM moderation_review_cases");
    }

    private int timeouts() {
        return number("SELECT analysis_timeouts FROM moderation_admission_guards");
    }

    private int number(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private List<DeliveryStatus> deliver(ReviewEvent... events) {
        List<DeliveryResult> results = send(events).join().getResultsList();
        assertThat(results).extracting(DeliveryResult::getEventId)
            .containsExactlyElementsOf(List.of(events).stream().map(ReviewEvent::getEventId).toList());
        return results.stream().map(DeliveryResult::getStatus).toList();
    }

    private CompletableFuture<DeliverBatchResponse> send(ReviewEvent... events) {
        CompletableFuture<DeliverBatchResponse> response = new CompletableFuture<>();
        DeliverBatchRequest request = DeliverBatchRequest.newBuilder().addAllEvents(List.of(events)).build();
        videoReviewEventsGrpcService.deliverBatch(request, new StreamObserver<>() {
            @Override
            public void onNext(DeliverBatchResponse value) {
                response.complete(value);
            }

            @Override
            public void onError(Throwable error) {
                response.completeExceptionally(error);
            }

            @Override
            public void onCompleted() {
            }
        });
        return response;
    }

    private static CountPushUpsResponse disabled() {
        return CountPushUpsResponse.newBuilder().setDisabled(Empty.getDefaultInstance()).build();
    }

    private static CountPushUpsResponse counted(Integer... values) {
        return CountPushUpsResponse.newBuilder().setOk(PushUpEstimate.newBuilder()
            .setCounterVersion("v1").addAllCandidateCounts(List.of(values))).build();
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static ReviewEvent admitted() {
        ReviewTaskSnapshot task = ReviewTaskSnapshot.newBuilder()
            .setSchemaVersion(1).setExerciseId(2).setVariationId(2)
            .setExerciseName("Push-ups").setVariationName("Standard")
            .setDescription("Standard push-ups").setInstructions("Lower and raise")
            .setTarget(ReviewTaskTarget.newBuilder().setMetric(ReviewTaskTarget.Metric.REPETITIONS)
                .setUnit(ReviewTaskTarget.Unit.REP).setValue(30))
            .build();
        String submission = id();
        ProofReviewAdmitted.Builder data = ProofReviewAdmitted.newBuilder()
            .setSubmissionId(submission).setTaskId(id()).setAdmissionId(id()).setAdmissionVersion(1)
            .setAssetId(id()).setAssetGeneration(1).setTaskSnapshot(task);
        return ReviewEvent.newBuilder().setEventId(id()).setEventType("proof.review_admitted")
            .setSchemaVersion(1).setProducer("challenge").setOccurredAt(Timestamps.fromSeconds(1797411603))
            .setCorrelationId(submission).setData(ReviewEventData.newBuilder().setProofReviewAdmitted(data)).build();
    }

    private static ReviewEvent anotherId(ReviewEvent original) {
        return original.toBuilder().setEventId(id()).build();
    }

    private static ReviewEvent change(ReviewEvent event, ProofReviewAdmitted.Builder data) {
        return event.toBuilder().setData(ReviewEventData.newBuilder().setProofReviewAdmitted(data)).build();
    }

    private static ReviewEvent version(ReviewEvent original, long version) {
        return change(anotherId(original), original.getData().getProofReviewAdmitted().toBuilder()
            .setAdmissionVersion(version));
    }

    private static ReviewEvent revoked(ReviewEvent original, long version) {
        ProofReviewAdmitted data = original.getData().getProofReviewAdmitted();
        ProofReviewAdmissionRevoked.Builder revoked = ProofReviewAdmissionRevoked.newBuilder()
            .setAdmissionId(data.getAdmissionId()).setAdmissionVersion(version)
            .setTaskId(data.getTaskId()).setSubmissionId(data.getSubmissionId())
            .setRevokedAt(original.getOccurredAt()).setReasonCode("APPEAL_PENDING");
        return original.toBuilder().setEventId(id()).setEventType("proof.review_admission_revoked")
            .setData(ReviewEventData.newBuilder().setProofReviewAdmissionRevoked(revoked)).build();
    }
}
