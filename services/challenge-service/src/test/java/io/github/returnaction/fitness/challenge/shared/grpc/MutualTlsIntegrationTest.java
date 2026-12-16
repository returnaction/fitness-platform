package io.github.returnaction.fitness.challenge.shared.grpc;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.AUTHORIZED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.ALLOWED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.protobuf.util.JsonFormat;
import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;
import io.github.returnaction.fitness.challenge.review.client.ModerationDeliveryClient;
import io.github.returnaction.fitness.challenge.review.scheduler.ReviewDeliveryJob;
import io.github.returnaction.fitness.challenge.review.service.ReviewAdmissionService;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ChallengeReviewAdmissionGrpc;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ModerationReviewDecided;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ProofReviewAdmissionRevoked;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ProofReviewAdmitted;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEventData;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskSnapshot;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewTaskTarget;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewVerdict;
import io.github.returnaction.fitness.contracts.video.review.events.v1.UploadFailureCode;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReady;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoUploadFailed;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc.ChallengeTaskAccessServiceBlockingStub;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContextBuilder;
import java.math.BigInteger;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет права на реальном gRPC-сервере Challenge с одноразовыми сертификатами. */
@Testcontainers
@SpringBootTest(properties = {
    "challenge.review-delivery.enabled=true",
    "challenge.review-delivery.fixed-delay=1h"
})
@ActiveProfiles("test")
@DirtiesContext
@Sql("/migration/proof-task.sql")
@Sql(statements = {
    "TRUNCATE challenge_inbox, challenge_outbox",
    "INSERT INTO participant_task_states SELECT p.id, t.id FROM challenge_participants p CROSS JOIN challenge_tasks t"
})
@Import(MutualTlsIntegrationTest.AppealFixture.class)
class MutualTlsIntegrationTest {

    private static final String VIDEO_PROOF = "spiffe://fitness.local/video-proof-service";
    private static final String MODERATION = "spiffe://fitness.local/moderation-service";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired JdbcClient jdbc;
    @Autowired AppealFixture appealFixture;
    @Autowired TaskProgressService taskProgressService;
    @Autowired ReviewDeliveryJob reviewDeliveryJob;
    @MockitoBean ModerationDeliveryClient moderationDeliveryClient;
    @MockitoBean Clock clock;
    @MockitoBean AccountsProfileClient accounts;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean ExerciseCatalogClient catalog;

    private static KeyPair ca;
    private static X509Certificate root;
    private static int port;
    @TempDir static Path directory;
    private ManagedChannel channel;

    private final CheckTaskAccessRequest task = CheckTaskAccessRequest.newBuilder()
        .setUserId("11111111-1111-4111-8111-111111111111")
        .setTaskId("22222222-2222-4222-8222-222222222222")
        .build();
    private final BeginProofUploadRequest upload = BeginProofUploadRequest.newBuilder()
        .setUserId(task.getUserId())
        .setTaskId(task.getTaskId())
        .setOperationId(UUID.randomUUID().toString())
        .setSubmissionId(UUID.randomUUID().toString())
        .build();

    /** Сертификат сервера разрешает только DNS-имя localhost, чтобы проверить отказ для IP. */
    @BeforeAll
    static void certificates() throws Exception {
        ca = keyPair();
        root = certificate(ca, ca, "CA", null);
        KeyPair serverKey = keyPair();
        X509Certificate serverCert = certificate(ca, serverKey, "localhost",
            new GeneralName(GeneralName.dNSName, "localhost"));
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        pem(directory.resolve("server.pem"), serverCert);
        pem(directory.resolve("server.key"), serverKey.getPrivate());
        pem(directory.resolve("ca.pem"), root);
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("challenge.grpc.port", () -> port);
        registry.add("challenge.grpc.certificate", () -> directory.resolve("server.pem").toString());
        registry.add("challenge.grpc.private-key", () -> directory.resolve("server.key").toString());
        registry.add("challenge.grpc.trust-certificate", () -> directory.resolve("ca.pem").toString());
    }

    @BeforeEach
    void serverTime() {
        when(clock.instant()).thenReturn(Instant.now());
    }

    @AfterEach
    void disconnect() {
        if (channel != null) {
            channel.shutdownNow();
        }
    }

    @Test
    void videoProofChecksAccessAndRecoversCommittedAuthorization() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        CheckTaskAccessResponse response = client.checkTaskAccess(task);
        assertThat(response.getDecision()).isEqualTo(ALLOWED);
        assertThat(response.getChallengeId()).isEqualTo("33333333-3333-4333-8333-333333333333");
        assertThat(authorizationIds()).isEmpty();

        BeginProofUploadResponse result = client.beginProofUpload(upload);
        assertThat(result.getOutcome()).isEqualTo(AUTHORIZED);
        assertThat(result.getOperationId()).isEqualTo(upload.getOperationId());
        ProofUploadAuthorization authorization = result.getAuthorization();
        assertThat(authorization.getSubmissionId()).isEqualTo(upload.getSubmissionId());
        assertThat(authorization.getChallengeId()).isEqualTo(response.getChallengeId());
        assertThat(authorization.getTaskDeadlineAt()).isEqualTo(response.getDeadlineAt());
        assertThat(authorization.getTaskSnapshot().getExerciseName()).isEqualTo("Push-ups");
        assertThat(authorizationIds()).containsExactly(authorization.getAuthorizationId());
        assertThat(client.beginProofUpload(upload)).isEqualTo(result);
        assertThat(authorizationIds()).containsExactly(authorization.getAuthorizationId());
        verifyNoInteractions(accounts, coins, catalog);
    }

    @Test
    void acknowledgesAfterCommitAndChecksVersionAndBindingsForBothServices() throws Exception {
        ProofUploadAuthorization proof = connect("localhost", ca, VIDEO_PROOF).beginProofUpload(upload).getAuthorization();
        ReviewEvent ready = ready(proof);
        ReviewEvent missing = ready.toBuilder().setEventId(id()).setData(ReviewEventData.newBuilder()
            .setVideoReady(ready.getData().getVideoReady().toBuilder().setAuthorizationId(id()))).build();

        assertThat(deliver(missing, ready)).containsExactly(DeliveryStatus.RETRY, DeliveryStatus.ACCEPTED);
        assertThat(deliver(ready, ready.toBuilder().setEventId(id()).build())).containsOnly(DeliveryStatus.ACCEPTED);
        assertThat(count("challenge_inbox")).isEqualTo(2);
        assertThat(count("challenge_outbox")).isOne();

        ProofReviewAdmitted.Builder admission = ProofReviewAdmitted.newBuilder();
        JsonFormat.parser().merge(jdbc.sql("SELECT payload::text FROM challenge_outbox")
            .query(String.class).single(), admission);
        assertThat(admission.getSubmissionId()).isEqualTo(proof.getSubmissionId());
        assertThat(admission.getTaskId()).isEqualTo(task.getTaskId());
        assertThat(admission.getAssetId()).isEqualTo(ready.getData().getVideoReady().getAssetId());
        assertThat(admission.getAssetGeneration()).isOne();
        assertThat(admission.getAdmissionVersion()).isOne();
        assertThat(admission.getTaskSnapshot()).isEqualTo(ReviewTaskSnapshot.newBuilder()
            .setSchemaVersion(1).setExerciseId(2).setVariationId(2)
            .setExerciseName("Push-ups").setVariationName("Standard")
            .setDescription("Standard push-ups.").setInstructions("Keep your body straight.")
            .setTarget(ReviewTaskTarget.newBuilder().setMetric(ReviewTaskTarget.Metric.REPETITIONS)
                .setUnit(ReviewTaskTarget.Unit.REP).setValue(10))
            .build());
        assertThat(jdbc.sql("SELECT jsonb_typeof(payload #> '{taskSnapshot,target,value}') FROM challenge_outbox")
            .query(String.class).single()).isEqualTo("number");
        CheckReviewAdmissionRequest check = CheckReviewAdmissionRequest.newBuilder()
            .setRequestId(id()).setSubmissionId(admission.getSubmissionId()).setTaskId(admission.getTaskId())
            .setAdmissionId(admission.getAdmissionId()).setAdmissionVersion(admission.getAdmissionVersion()).build();
        assertThat(check.getAdmissionId()).isEqualTo(checkRequest(proof).getAdmissionId());
        assertThat(check(check).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
        assertThat(check(check.toBuilder().setSubmissionId(id()).build()).getStatus())
            .isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(check(check.toBuilder().setTaskId(id()).build()).getStatus())
            .isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThatThrownBy(() -> check(check.toBuilder().setAdmissionId(id()).build()))
            .isInstanceOfSatisfying(StatusRuntimeException.class, error ->
                assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
        assertThatThrownBy(() -> check(check.toBuilder().setRequestId("invalid").build()))
            .isInstanceOfSatisfying(StatusRuntimeException.class, error ->
                assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));

        channel.shutdownNow();
        connect("localhost", ca, "spiffe://fitness.local/moderation-service");
        assertThat(check(check).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
        assertThatThrownBy(() -> deliver(ready)).isInstanceOfSatisfying(StatusRuntimeException.class, error ->
            assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        channel.shutdownNow();
        connect("localhost", ca, "spiffe://fitness.local/identity-service");
        assertThatThrownBy(() -> check(check)).isInstanceOfSatisfying(StatusRuntimeException.class, error ->
            assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
    }

    @Test
    void suspendsAccessAtOtherTaskDeadlineUntilTheSchedulerCommits() throws Exception {
        ProofUploadAuthorization proof = connect("localhost", ca, VIDEO_PROOF).beginProofUpload(upload).getAuthorization();
        anotherTask();
        Instant deadline = deadline(proof);
        when(clock.instant()).thenReturn(deadline.minusNanos(1));
        assertThat(deliver(ready(proof))).containsExactly(DeliveryStatus.ACCEPTED);
        CheckReviewAdmissionRequest request = checkRequest(proof);
        assertThat(check(request).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
        when(clock.instant()).thenReturn(deadline);
        assertThatThrownBy(() -> check(request)).isInstanceOfSatisfying(StatusRuntimeException.class, error ->
            assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
        taskProgressService.expireMissedTasks();
        assertThat(check(request).getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(check(request).getAdmissionVersion()).isEqualTo(2);
    }

    @Test
    void doesNotAdmitNewFileWhenAnotherTaskAlreadyMissedItsDeadline() throws Exception {
        ProofUploadAuthorization proof = connect("localhost", ca, VIDEO_PROOF).beginProofUpload(upload).getAuthorization();
        anotherTask();
        when(clock.instant()).thenReturn(deadline(proof));
        assertThat(deliver(ready(proof))).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(count("challenge_outbox")).isZero();
        assertThat(check(checkRequest(proof)).getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
    }

    @Test
    void timelyStartOfBothUploadsAllowsDelayedReadinessAfterTheExtraHour() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        ProofUploadAuthorization proof = client.beginProofUpload(upload).getAuthorization();
        BeginProofUploadRequest other = anotherTask();
        when(clock.instant()).thenReturn(deadline(proof).minusNanos(1));
        assertThat(client.beginProofUpload(other).getOutcome()).isEqualTo(AUTHORIZED);
        when(clock.instant()).thenReturn(deadline(proof).plusSeconds(3601));
        taskProgressService.expireMissedTasks();
        assertThat(deliver(ready(proof))).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(check(checkRequest(proof)).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
        assertThat(progress(proof)).isEqualTo("UNDER_REVIEW/ACTIVE");
    }

    private static Instant deadline(ProofUploadAuthorization proof) {
        return Instant.ofEpochSecond(proof.getTaskDeadlineAt().getSeconds(), proof.getTaskDeadlineAt().getNanos());
    }

    @Test
    void quarantinesChangedPayloadWrongBindingAndInvalidEnvelopeWithoutEliminatingParticipant() throws Exception {
        ProofUploadAuthorization proof = connect("localhost", ca, VIDEO_PROOF).beginProofUpload(upload).getAuthorization();
        ReviewEvent ready = ready(proof);
        assertThatThrownBy(() -> deliver(ready, ready)).isInstanceOfSatisfying(StatusRuntimeException.class, error ->
            assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        assertThat(count("challenge_inbox")).isZero();
        ReviewEvent bad = failed(proof).toBuilder().setProducer("moderation").build();
        ReviewEvent wrong = failed(proof.toBuilder().setTaskId(id()).build());
        ReviewEvent changed = failed(proof).toBuilder().setEventId(ready.getEventId()).build();
        assertThat(deliver(bad, wrong, ready)).containsOnly(DeliveryStatus.ACCEPTED);
        assertThat(deliver(changed)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(deliver(changed)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(deliver(ready)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(jdbc.sql("SELECT split_part(consumer, ':', 2) FROM challenge_inbox WHERE consumer LIKE 'quarantine:%'")
            .query(String.class).list()).containsExactlyInAnyOrder("INVALID_EVENT", "BINDING_MISMATCH", "ID_CONFLICT");
        assertThat(check(checkRequest(proof)).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
        assertThat(count("challenge_outbox")).isOne();
    }

    @Test
    void lateUploadRevokesOtherAdmissionAtomicallyAndRepeatDoesNotChangeVersion() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        ProofUploadAuthorization first = client.beginProofUpload(upload).getAuthorization();
        ProofUploadAuthorization second = client.beginProofUpload(anotherTask()).getAuthorization();
        assertThat(deliver(ready(first))).containsExactly(DeliveryStatus.ACCEPTED);
        CheckReviewAdmissionRequest check = checkRequest(first);
        ReviewEvent failure = failed(second);

        jdbc.sql("ALTER TABLE challenge_outbox ADD CONSTRAINT test_reject CHECK (event_type = 'proof.review_admitted')")
            .update();
        try {
            assertThat(deliver(failure)).containsExactly(DeliveryStatus.RETRY);
            assertThat(count("challenge_inbox")).isOne();
            assertThat(check(check).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
            assertThat(progress(second)).isEqualTo("UNDER_REVIEW/ACTIVE");
        } finally {
            jdbc.sql("ALTER TABLE challenge_outbox DROP CONSTRAINT test_reject").update();
        }
        assertThat(deliver(failure)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(deliver(failure, failure.toBuilder().setEventId(id()).build())).containsOnly(DeliveryStatus.ACCEPTED);
        assertThat(progress(second)).isEqualTo("FAILED/ELIMINATED");
        assertThat(check(check).getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(check(check).getAdmissionVersion()).isEqualTo(2);
        assertThat(count("challenge_outbox")).isEqualTo(2);
        assertThat(jdbc.sql("""
            SELECT payload->>'admissionId' FROM challenge_outbox
             WHERE event_type = 'proof.review_admission_revoked'
               AND payload->>'reasonCode' = 'PARTICIPATION_ENDED' AND payload->>'admissionVersion' = '2'
            """).query(String.class).single()).isEqualTo(check.getAdmissionId());
    }

    @Test
    void skipsPlayersEliminatedYesterdayAndRevokesWaitingAdmissionForMissedTaskToday() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        appealFixture.previousDay();
        jdbc.sql("""
            UPDATE participant_task_states SET status = 'FAILED'
             WHERE status = 'AWAITING_APPEAL' AND participant_id IN (
                 SELECT id FROM challenge_participants WHERE join_sequence = 2)
            """).update();
        jdbc.sql("""
            UPDATE challenge_participants SET status = 'ELIMINATED',
                   eliminated_day_id = (SELECT id FROM challenge_days WHERE day_number = 1)
             WHERE join_sequence = 2
            """).update();

        ProofUploadAuthorization proof = client.beginProofUpload(upload).getAuthorization();
        anotherTask();
        assertThat(deliver(ready(proof))).containsExactly(DeliveryStatus.ACCEPTED);
        CheckReviewAdmissionRequest waiting = checkRequest(proof);
        assertThat(count("challenge_outbox")).isZero();
        when(clock.instant()).thenReturn(deadline(proof));
        taskProgressService.expireMissedTasks();
        taskProgressService.expireMissedTasks();

        assertThat(jdbc.sql("""
            SELECT p.join_sequence || '/' || s.status FROM participant_task_states s
            JOIN challenge_participants p ON p.id = s.participant_id
            JOIN challenge_tasks t ON t.id = s.task_id
            JOIN challenge_days d ON d.id = t.challenge_day_id
            WHERE d.day_number = 2 AND p.status = 'ELIMINATED' ORDER BY p.join_sequence, t.position
            """).query(String.class).list()).containsExactly(
                "1/UNDER_REVIEW", "1/FAILED", "2/NOT_STARTED", "2/NOT_STARTED");
        ProofReviewAdmissionRevoked.Builder revoked = ProofReviewAdmissionRevoked.newBuilder();
        JsonFormat.parser().merge(jdbc.sql("SELECT payload::text FROM challenge_outbox")
            .query(String.class).single(), revoked);
        assertThat(revoked.getAdmissionId()).isEqualTo(waiting.getAdmissionId());
        assertThat(revoked.getSubmissionId()).isEqualTo(proof.getSubmissionId());
        assertThat(revoked.getTaskId()).isEqualTo(proof.getTaskId());
        assertThat(revoked.getAdmissionVersion()).isEqualTo(2);
        assertThat(revoked.getRevokedAt()).isEqualTo(proof.getTaskDeadlineAt());
        assertThat(revoked.getReasonCode()).isEqualTo("PARTICIPATION_ENDED");
    }

    @Test
    void waitsForEarlierAppealAndReusesAdmissionIdOnRelease() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        appealFixture.previousDay();
        ProofUploadAuthorization proof = client.beginProofUpload(upload).getAuthorization();
        assertThat(deliver(ready(proof))).containsExactly(DeliveryStatus.ACCEPTED);
        CheckReviewAdmissionRequest waiting = checkRequest(proof);
        assertThat(check(waiting).getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(count("challenge_outbox")).isZero();
        appealFixture.release(UUID.fromString(proof.getParticipantId()));
        CheckReviewAdmissionResponse stale = check(waiting);
        assertThat(stale.getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(stale.getAdmissionVersion()).isEqualTo(2);
        assertThat(check(waiting.toBuilder().setAdmissionVersion(2).build()).getStatus())
            .isEqualTo(ReviewAdmissionStatus.ACTIVE);
        assertThat(count("challenge_outbox")).isOne();
    }

    @Test
    void acceptsDecisionOnlyFromModerationAndSeparatesFailuresInTheSameBatch() throws Exception {
        ProofUploadAuthorization proof = admitted();
        ReviewEvent approved = decision(proof, ReviewVerdict.APPROVE);
        assertThatThrownBy(() -> deliver(ready(proof), approved))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
        assertThat(count("challenge_inbox")).isOne();
        asModeratorService();
        ModerationReviewDecided.Builder decision = approved.getData().getModerationReviewDecided().toBuilder();
        ReviewEvent unknown = withDecision(approved, decision.clone().setAdmissionId(id()));
        ReviewEvent stale = withDecision(approved, decision.clone().setAdmissionVersion(2));
        ReviewEvent wrong = withDecision(approved, decision.clone().setTaskId(id()));
        ReviewEvent bad = withDecision(approved, decision.clone().setReason("Нарушена техника"));
        assertThat(deliver(unknown, stale, wrong, bad)).containsExactly(DeliveryStatus.RETRY, DeliveryStatus.ACCEPTED,
            DeliveryStatus.ACCEPTED, DeliveryStatus.ACCEPTED);
        assertThat(progress(proof)).isEqualTo("UNDER_REVIEW/ACTIVE");
        assertThat(deliver(unknown, approved)).containsExactly(DeliveryStatus.RETRY, DeliveryStatus.ACCEPTED);
        assertThat(deliver(approved, approved.toBuilder().setEventId(id()).build())).containsOnly(DeliveryStatus.ACCEPTED);
        assertThat(progress(proof)).isEqualTo("COMPLETED/ACTIVE");
        assertThat(check(checkRequest(proof)).getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(jdbc.sql("SELECT decision_id::text FROM challenge_proof_authorizations")
            .query(String.class).single()).isEqualTo(decision.getDecisionId());
        assertThat(jdbc.sql("SELECT count(*) FROM challenge_inbox WHERE consumer LIKE 'quarantine:%'")
            .query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void expiresExactlyAtTwentyFourHoursFromDecisionEvenAfterLostReplyAndDelayedRedelivery() throws Exception {
        ProofUploadAuthorization proof = admitted();
        asModeratorService();
        Instant decidedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        ReviewEvent technique = decision(proof, ReviewVerdict.DISAPPROVE_TECHNIQUE);
        Instant expires = decidedAt.plus(Duration.ofHours(24));
        when(clock.instant()).thenReturn(expires.minusNanos(1));
        assertThat(deliver(technique)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(deliver(technique, technique.toBuilder().setEventId(id()).build()))
            .containsOnly(DeliveryStatus.ACCEPTED);
        taskProgressService.expireMissedTasks();
        assertThat(progress(proof)).isEqualTo("AWAITING_APPEAL/AWAITING_DECISION");
        when(clock.instant()).thenReturn(expires);
        taskProgressService.expireMissedTasks();
        assertThat(deliver(technique)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(progress(proof)).isEqualTo("FAILED/ELIMINATED");
    }

    @Test
    void expiredAppealClosesSameDayAdmissionEvenBeforeScheduledElimination() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        ProofUploadAuthorization first = client.beginProofUpload(upload).getAuthorization();
        ProofUploadAuthorization second = client.beginProofUpload(anotherTask()).getAuthorization();
        assertThat(deliver(ready(first), ready(second))).containsOnly(DeliveryStatus.ACCEPTED);
        asModeratorService();
        Instant expires = clock.instant().truncatedTo(ChronoUnit.MICROS).plus(Duration.ofHours(24));
        assertThat(deliver(decision(first, ReviewVerdict.DISAPPROVE_TECHNIQUE))).containsExactly(DeliveryStatus.ACCEPTED);
        CheckReviewAdmissionRequest request = checkRequest(second);
        when(clock.instant()).thenReturn(expires.minusNanos(1));
        assertThat(check(request).getStatus()).isEqualTo(ReviewAdmissionStatus.ACTIVE);
        ReviewEvent approve = decision(second, ReviewVerdict.APPROVE);
        when(clock.instant()).thenReturn(expires);
        assertThat(check(request).getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(deliver(approve)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(progress(second)).isEqualTo("UNDER_REVIEW/AWAITING_DECISION");
        assertThat(jdbc.sql("SELECT count(decision_id) FROM challenge_proof_authorizations")
            .query(Integer.class).single()).isOne();
        taskProgressService.expireMissedTasks();
        assertThat(progress(first)).isEqualTo("FAILED/ELIMINATED");
        assertThat(check(request).getAdmissionVersion()).isEqualTo(2);
    }

    @Test
    void neverGrantsAppealOnFirstDeliveryAtTheDeadline() throws Exception {
        ProofUploadAuthorization proof = admitted();
        asModeratorService();
        ReviewEvent technique = decision(proof, ReviewVerdict.DISAPPROVE_TECHNIQUE);
        Instant expires = clock.instant().truncatedTo(ChronoUnit.MICROS).plus(Duration.ofHours(24));
        when(clock.instant()).thenReturn(expires);
        assertThat(deliver(technique)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(progress(proof)).isEqualTo("FAILED/ELIMINATED");
    }

    @ParameterizedTest
    @EnumSource(value = ReviewVerdict.class, names = {
        "DISAPPROVE_WRONG_EXERCISE_OR_REPS", "REJECT_UNSUITABLE_CONTENT"
    })
    void finalFailureCancelsAnotherAppealInTheSameDayAndRollsBackOnFailure(ReviewVerdict verdict) throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        ProofUploadAuthorization first = client.beginProofUpload(upload).getAuthorization();
        ProofUploadAuthorization second = client.beginProofUpload(anotherTask()).getAuthorization();
        assertThat(deliver(ready(first), ready(second))).containsOnly(DeliveryStatus.ACCEPTED);
        asModeratorService();
        assertThat(deliver(decision(first, ReviewVerdict.DISAPPROVE_TECHNIQUE))).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(progress(first)).isEqualTo("AWAITING_APPEAL/AWAITING_DECISION");
        assertThat(progress(second)).isEqualTo("UNDER_REVIEW/AWAITING_DECISION");
        ReviewEvent failure = decision(second, verdict);
        jdbc.sql("ALTER TABLE challenge_participants ADD CONSTRAINT test_active CHECK (status <> 'ELIMINATED')").update();
        try {
            assertThat(deliver(failure)).containsExactly(DeliveryStatus.RETRY);
            assertThat(progress(first)).isEqualTo("AWAITING_APPEAL/AWAITING_DECISION");
            assertThat(progress(second)).isEqualTo("UNDER_REVIEW/AWAITING_DECISION");
            assertThat(count("challenge_inbox")).isEqualTo(3);
            assertThat(jdbc.sql("SELECT count(decision_id) FROM challenge_proof_authorizations")
                .query(Integer.class).single()).isOne();
        } finally {
            jdbc.sql("ALTER TABLE challenge_participants DROP CONSTRAINT test_active").update();
        }
        assertThat(deliver(failure)).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(progress(first)).isEqualTo("FAILED/ELIMINATED");
        assertThat(progress(second)).isEqualTo("FAILED/ELIMINATED");
        assertThat(jdbc.sql("SELECT reason FROM challenge_proof_authorizations WHERE verdict = ?")
            .param(verdict.name()).query(String.class).single())
            .isEqualTo(failure.getData().getModerationReviewDecided().getReason());
    }

    @Test
    void concurrentSuccessCannotUndoFinalFailureAndRevocation() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        ProofUploadAuthorization first = client.beginProofUpload(upload).getAuthorization();
        ProofUploadAuthorization second = client.beginProofUpload(anotherTask()).getAuthorization();
        assertThat(deliver(ready(first), ready(second))).containsOnly(DeliveryStatus.ACCEPTED);
        asModeratorService();
        ReviewEvent approve = decision(first, ReviewVerdict.APPROVE);
        ReviewEvent reject = decision(second, ReviewVerdict.REJECT_UNSUITABLE_CONTENT);
        CyclicBarrier start = new CyclicBarrier(2);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<List<DeliveryStatus>> result = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return deliver(approve);
            });
            start.await(5, TimeUnit.SECONDS);
            assertThat(deliver(reject)).containsExactly(DeliveryStatus.ACCEPTED);
            assertThat(result.get(10, TimeUnit.SECONDS)).containsExactly(DeliveryStatus.ACCEPTED);
        }
        assertThat(progress(second)).isEqualTo("FAILED/ELIMINATED");
        assertThat(progress(first)).isIn("UNDER_REVIEW/ELIMINATED", "COMPLETED/ELIMINATED");
        assertThat(deliver(approve.toBuilder().setEventId(id()).build())).containsExactly(DeliveryStatus.ACCEPTED);
        assertThat(progress(second)).isEqualTo("FAILED/ELIMINATED");
    }

    @Test
    void deliversOneAtATimeSkipsRetryAndResendsOnlyUnacknowledged(@Autowired ScheduledTaskHolder tasks)
        throws Exception {
        String method = ReviewDeliveryJob.class.getName() + ".deliver";
        assertThat(tasks.getScheduledTasks()).filteredOn(task -> method.equals(task.toString()))
            .singleElement().satisfies(task -> {
                FixedDelayTask delay = (FixedDelayTask) task.getTask();
                assertThat(delay.getInitialDelayDuration()).isEqualTo(Duration.ZERO);
                assertThat(delay.getIntervalDuration()).isEqualTo(Duration.ofHours(1));
            });
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        ProofUploadAuthorization first = client.beginProofUpload(upload).getAuthorization();
        ProofUploadAuthorization second = client.beginProofUpload(anotherTask()).getAuthorization();
        assertThat(deliver(ready(first), ready(second))).containsOnly(DeliveryStatus.ACCEPTED);
        List<String> expected = jdbc.sql("SELECT event_id::text FROM challenge_outbox ORDER BY created_at, event_id")
            .query(String.class).list();
        List<ReviewEvent> sent = new ArrayList<>();
        when(moderationDeliveryClient.deliver(any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            DeliverBatchRequest request = call.getArgument(0);
            assertThat(request.getEventsCount()).isOne();
            ReviewEvent event = request.getEvents(0);
            sent.add(event);
            if (sent.size() == 3) {
                throw Status.DEADLINE_EXCEEDED.asRuntimeException();
            }
            DeliveryStatus status = sent.size() == 1 ? DeliveryStatus.RETRY : DeliveryStatus.ACCEPTED;
            return DeliverBatchResponse.newBuilder().addResults(DeliveryResult.newBuilder()
                .setEventId(event.getEventId()).setStatus(status)).build();
        });
        reviewDeliveryJob.deliver();
        assertThat(sent).extracting(ReviewEvent::getEventId).containsExactlyElementsOf(expected);
        assertThat(sent.getFirst().getProducer()).isEqualTo("challenge");
        assertThat(sent.getFirst().getData().getProofReviewAdmitted().getTaskSnapshot().getExerciseId()).isEqualTo(2);
        reviewDeliveryJob.deliver();
        reviewDeliveryJob.deliver();
        reviewDeliveryJob.deliver();
        assertThat(sent).containsExactly(sent.getFirst(), sent.get(1), sent.getFirst(), sent.getFirst());
        assertThat(jdbc.sql("SELECT count(published_at) FROM challenge_outbox").query(Integer.class).single())
            .isEqualTo(2);
    }

    private ProofUploadAuthorization admitted() throws Exception {
        ProofUploadAuthorization proof = connect("localhost", ca, VIDEO_PROOF).beginProofUpload(upload).getAuthorization();
        assertThat(deliver(ready(proof))).containsExactly(DeliveryStatus.ACCEPTED);
        return proof;
    }

    private void asModeratorService() throws Exception {
        channel.shutdownNow();
        connect("localhost", ca, MODERATION);
    }

    private static ReviewEvent withDecision(ReviewEvent source, ModerationReviewDecided.Builder decision) {
        return source.toBuilder().setEventId(id())
            .setData(ReviewEventData.newBuilder().setModerationReviewDecided(decision)).build();
    }

    private ReviewEvent decision(ProofUploadAuthorization proof, ReviewVerdict verdict) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        ModerationReviewDecided.Builder decision = ModerationReviewDecided.newBuilder()
            .setDecisionId(id()).setCaseId(id()).setSubmissionId(proof.getSubmissionId()).setTaskId(proof.getTaskId())
            .setAdmissionId(checkRequest(proof).getAdmissionId()).setAdmissionVersion(1)
            .setVerdict(verdict).setDecidedAt(Timestamps.fromMicros(ChronoUnit.MICROS.between(Instant.EPOCH, now)));
        switch (verdict) {
            case REJECT_UNSUITABLE_CONTENT -> decision.setReason("Неподходящее видео");
            case DISAPPROVE_WRONG_EXERCISE_OR_REPS -> decision.setReason("Мало повторений");
            case DISAPPROVE_TECHNIQUE -> decision.setReason("Нарушена техника");
            case APPROVE -> { }
            default -> throw new IllegalArgumentException();
        }
        return withDecision(event(proof, "moderation.review_decided").setProducer("moderation").build(), decision);
    }

    /** Моделирует только границы появления и завершения апелляции вне реализации T003. */
    static class AppealFixture {
        @Autowired JdbcClient jdbc;
        @Autowired ReviewAdmissionService reviewAdmissionService;

        @Transactional
        public void previousDay() {
            jdbc.sql("UPDATE challenges SET duration_days = 2, started_at = started_at - interval '1 day'").update();
            jdbc.sql("UPDATE challenge_days SET day_number = 2").update();
            jdbc.sql("""
                INSERT INTO challenge_days (id, challenge_id, day_number, opens_at, deadline_at)
                SELECT gen_random_uuid(), id, 1, started_at, started_at + interval '1 day' FROM challenges
                """).update();
            jdbc.sql("""
                INSERT INTO challenge_tasks (id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                             target_snapshot, exercise_snapshot)
                SELECT gen_random_uuid(), d.id, 1, t.exercise_id, t.variation_id, t.target_value,
                       t.target_snapshot, t.exercise_snapshot
                  FROM challenge_tasks t CROSS JOIN challenge_days d WHERE d.day_number = 1
                """).update();
            jdbc.sql("""
                INSERT INTO participant_task_states (participant_id, task_id, status)
                SELECT p.id, t.id, 'AWAITING_APPEAL' FROM challenge_participants p
                CROSS JOIN challenge_tasks t JOIN challenge_days d ON d.id = t.challenge_day_id
                WHERE d.day_number = 1
                """).update();
            jdbc.sql("UPDATE challenge_participants SET status = 'AWAITING_DECISION'").update();
            jdbc.sql("""
                INSERT INTO challenge_proof_authorizations
                    (id, operation_id, submission_id, participant_id, task_id,
                     upload_started_at, task_deadline_at, upload_deadline_at)
                SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), s.participant_id, s.task_id,
                       d.opens_at, d.deadline_at, d.deadline_at + interval '1 hour'
                  FROM participant_task_states s JOIN challenge_tasks t ON t.id = s.task_id
                  JOIN challenge_days d ON d.id = t.challenge_day_id WHERE d.day_number = 1
                """).update();
        }

        @Transactional
        public void release(UUID participantId) {
            jdbc.sql("UPDATE challenge_participants SET status = 'ACTIVE' WHERE id = ?").param(participantId).update();
            jdbc.sql("""
                UPDATE participant_task_states SET status = 'COMPLETED'
                 WHERE participant_id = ? AND status = 'AWAITING_APPEAL'
                """).param(participantId).update();
            reviewAdmissionService.reconcile(participantId);
        }
    }

    private BeginProofUploadRequest anotherTask() {
        UUID other = jdbc.sql("""
            INSERT INTO challenge_tasks (id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                         target_snapshot, exercise_snapshot)
            SELECT gen_random_uuid(), challenge_day_id, 2, exercise_id, variation_id, target_value,
                   target_snapshot, exercise_snapshot FROM challenge_tasks WHERE id = ? RETURNING id
            """).param(UUID.fromString(task.getTaskId())).query(UUID.class).single();
        jdbc.sql("INSERT INTO participant_task_states SELECT id, ? FROM challenge_participants").param(other).update();
        return upload.toBuilder().setTaskId(other.toString()).setOperationId(id()).setSubmissionId(id()).build();
    }

    private String progress(ProofUploadAuthorization proof) {
        return jdbc.sql("""
            SELECT s.status || '/' || p.status FROM participant_task_states s
            JOIN challenge_participants p ON p.id = s.participant_id WHERE s.participant_id = ? AND s.task_id = ?
            """).param(UUID.fromString(proof.getParticipantId())).param(UUID.fromString(proof.getTaskId()))
            .query(String.class).single();
    }

    private CheckReviewAdmissionRequest checkRequest(ProofUploadAuthorization proof) {
        String admission = jdbc.sql("SELECT admission_id::text FROM challenge_proof_authorizations WHERE id = ?")
            .param(UUID.fromString(proof.getAuthorizationId())).query(String.class).single();
        return CheckReviewAdmissionRequest.newBuilder()
            .setRequestId(id()).setSubmissionId(proof.getSubmissionId()).setTaskId(proof.getTaskId())
            .setAdmissionId(admission).setAdmissionVersion(1).build();
    }

    private CheckReviewAdmissionResponse check(CheckReviewAdmissionRequest request) {
        return ChallengeReviewAdmissionGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS)
            .checkReviewAdmission(request);
    }

    private List<DeliveryStatus> deliver(ReviewEvent... events) {
        return VideoReviewEventsGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS)
            .deliverBatch(DeliverBatchRequest.newBuilder().addAllEvents(List.of(events)).build())
            .getResultsList().stream().map(DeliveryResult::getStatus).toList();
    }

    private static ReviewEvent ready(ProofUploadAuthorization proof) {
        VideoReady.Builder ready = VideoReady.newBuilder()
            .setAssetGeneration(1).setAssetId(id()).setAuthorizationId(proof.getAuthorizationId())
            .setSubmissionId(proof.getSubmissionId()).setTaskId(proof.getTaskId());
        return event(proof, "video.ready").setData(ReviewEventData.newBuilder().setVideoReady(ready)).build();
    }

    private static ReviewEvent failed(ProofUploadAuthorization proof) {
        VideoUploadFailed.Builder failed = VideoUploadFailed.newBuilder()
            .setFailureCode(UploadFailureCode.UPLOAD_DEADLINE_PASSED).setAuthorizationId(proof.getAuthorizationId())
            .setSubmissionId(proof.getSubmissionId()).setTaskId(proof.getTaskId());
        return event(proof, "video.upload_failed").setData(ReviewEventData.newBuilder().setVideoUploadFailed(failed)).build();
    }

    private static ReviewEvent.Builder event(ProofUploadAuthorization proof, String type) {
        return ReviewEvent.newBuilder().setProducer("video-proof").setEventType(type).setSchemaVersion(1)
            .setEventId(id()).setCorrelationId(proof.getSubmissionId()).setOccurredAt(Timestamps.now());
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private int count(String table) {
        return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
    }

    @Test
    void rejectsAnotherTrustedService() throws Exception {
        assertRejected(connect("localhost", ca, "spiffe://fitness.local/identity-service"),
            Status.Code.PERMISSION_DENIED);
    }

    @Test
    void rejectsClientWithoutCertificate() throws Exception {
        assertRejected(connect("localhost", null, null), Status.Code.UNAVAILABLE);
    }

    @Test
    void rejectsVideoProofCertificateFromUnknownIssuer() throws Exception {
        assertRejected(connect("localhost", keyPair(), VIDEO_PROOF), Status.Code.UNAVAILABLE);
    }

    @Test
    void rejectsServerNameOutsideSan() throws Exception {
        assertRejected(connect("127.0.0.1", ca, VIDEO_PROOF), Status.Code.UNAVAILABLE);
    }

    /** Оба RPC недоступны даже для корректного запроса по открытому заданию. */
    private void assertRejected(ChallengeTaskAccessServiceBlockingStub client, Status.Code expected) {
        assertThatThrownBy(() -> client.checkTaskAccess(task))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(expected));
        assertThatThrownBy(() -> client.beginProofUpload(upload))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(expected));
        assertThat(authorizationIds()).isEmpty();
    }

    private List<String> authorizationIds() {
        return jdbc.sql("SELECT id::text FROM challenge_proof_authorizations").query(String.class).list();
    }

    /** Клиент доверяет одному корню сервера даже в сценарии с чужим издателем клиента. */
    private ChallengeTaskAccessServiceBlockingStub connect(String host, KeyPair issuer, String identity) throws Exception {
        SslContextBuilder tls = GrpcSslContexts.forClient().trustManager(root);
        if (issuer != null) {
            KeyPair client = keyPair();
            X509Certificate clientCert = certificate(issuer, client, "Video Proof",
                new GeneralName(GeneralName.uniformResourceIdentifier, identity));
            tls.keyManager(client.getPrivate(), clientCert);
        }
        channel = NettyChannelBuilder.forAddress(host, port).sslContext(tls.build()).build();
        return ChallengeTaskAccessServiceGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
    }

    /** Создаёт отдельную пару ключей для каждого участника. */
    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** Записывает ключ или сертификат для загрузки сервером из временного каталога. */
    private static void pem(Path file, Object value) throws Exception {
        try (JcaPEMWriter writer = new JcaPEMWriter(Files.newBufferedWriter(file))) {
            writer.writeObject(value);
        }
    }

    /** Выпускает временный корневой сертификат или сертификат участника с заданным SAN. */
    private static X509Certificate certificate(KeyPair issuer, KeyPair key, String name, GeneralName san) throws Exception {
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            new X500Name("CN=CA"),
            new BigInteger(128, new SecureRandom()),
            Date.from(now.minusSeconds(60)),
            Date.from(now.plusSeconds(3600)),
            new X500Name("CN=" + name),
            key.getPublic()
        );
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(san == null));
        if (san != null) {
            builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(san));
        }
        return new JcaX509CertificateConverter().getCertificate(
            builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuer.getPrivate())));
    }
}
