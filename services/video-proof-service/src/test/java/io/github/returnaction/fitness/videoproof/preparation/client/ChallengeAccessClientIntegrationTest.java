package io.github.returnaction.fitness.videoproof.preparation.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.protobuf.Timestamp;
import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ChallengeReviewAdmissionGrpc;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionRequest;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchResponse;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryResult;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliveryStatus;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEvent;
import io.github.returnaction.fitness.contracts.video.review.events.v1.ReviewEventData;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReady;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.github.returnaction.fitness.videoproof.preparation.exception.TaskNotFoundException;
import io.grpc.Context;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import io.grpc.stub.StreamObserver;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Проверяет настоящий канал клиента с одноразовыми сертификатами и тестовым Challenge. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Timeout(30)
class ChallengeAccessClientIntegrationTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final CheckTaskAccessResponse ALLOWED = CheckTaskAccessResponse.newBuilder()
        .setDecision(TaskAccessDecision.ALLOWED)
        .setServerTime(Timestamp.newBuilder().setSeconds(100))
        .setDeadlineAt(Timestamp.newBuilder().setSeconds(120))
        .setChallengeId(UUID.randomUUID().toString())
        .build();

    private final ChallengeStub challenge = new ChallengeStub();
    private final ReviewStub review = new ReviewStub();
    private final AdmissionStub admission = new AdmissionStub();
    private final Clock clock = Clock.systemUTC();
    private Server server;
    private ChallengeAccessClient client;
    private Path directory;

    /** Поднимает сервер только на loopback с обязательным клиентским сертификатом. */
    @BeforeAll
    void start(@TempDir Path temp) throws Exception {
        directory = temp;
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair ca = generator.generateKeyPair();
        KeyPair service = generator.generateKeyPair();
        KeyPair caller = generator.generateKeyPair();
        X509Certificate root = certificate(ca, ca, "CA", null);
        pem("ca.pem", root);
        pem("server.pem", certificate(ca, service, "localhost", new GeneralName(GeneralName.dNSName, "localhost")));
        pem("server.key", service.getPrivate());
        pem("client.pem", certificate(ca, caller, "Video Proof",
            new GeneralName(GeneralName.uniformResourceIdentifier, "spiffe://fitness.local/video-proof-service")));
        pem("client.key", caller.getPrivate());

        server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
            .sslContext(GrpcSslContexts.forServer(temp.resolve("server.pem").toFile(), temp.resolve("server.key").toFile())
                .trustManager(root)
                .clientAuth(ClientAuth.REQUIRE)
                .build())
            .addService(challenge)
            .addService(review)
            .addService(admission)
            .build().start();
        client = clientFor("localhost");
    }

    /** Открывает канал с теми же файлами для проверки разных имён узла. */
    private ChallengeAccessClient clientFor(String host) throws Exception {
        return new ChallengeAccessClient(
            host,
            server.getPort(),
            directory.resolve("client.pem").toString(),
            directory.resolve("client.key").toString(),
            directory.resolve("ca.pem").toString(),
            3,
            clock
        );
    }

    @BeforeEach
    void resetReply() {
        challenge.calls.set(0);
        challenge.status = null;
        challenge.reply = ALLOWED;
    }

    @AfterAll
    void stop() throws Exception {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            assertThat(server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void checksAdmissionOverMutualTlsWithChallengeDeadline() {
        CheckReviewAdmissionRequest request = CheckReviewAdmissionRequest.newBuilder()
            .setRequestId(UUID.randomUUID().toString()).setTaskId(TASK.toString())
            .setSubmissionId(UUID.randomUUID().toString()).setAdmissionId(UUID.randomUUID().toString())
            .setAdmissionVersion(1).build();
        CheckReviewAdmissionResponse response = client.checkReviewAdmission(request);
        assertThat(admission.request).isEqualTo(request);
        assertThat(admission.remainingMillis).isBetween(1L, 3000L);
        assertThat(response.getStatus()).isEqualTo(ReviewAdmissionStatus.INACTIVE);
        assertThat(response.getAdmissionVersion()).isEqualTo(2);
    }

    /** Имитирует отзыв в Challenge до доставки уведомления об изменившейся версии. */
    private static final class AdmissionStub extends ChallengeReviewAdmissionGrpc.ChallengeReviewAdmissionImplBase {
        private volatile CheckReviewAdmissionRequest request;
        private volatile long remainingMillis;

        @Override
        public void checkReviewAdmission(CheckReviewAdmissionRequest input,
                                         StreamObserver<CheckReviewAdmissionResponse> observer) {
            request = input;
            remainingMillis = Context.current().getDeadline().timeRemaining(TimeUnit.MILLISECONDS);
            observer.onNext(CheckReviewAdmissionResponse.newBuilder()
                .setStatus(ReviewAdmissionStatus.INACTIVE).setAdmissionVersion(2).build());
            observer.onCompleted();
        }
    }

    @Test
    void retriesSameReadyEventAfterLostResponseAcrossMutualTls() {
        String submission = UUID.randomUUID().toString();
        VideoReady ready = VideoReady.newBuilder()
            .setSubmissionId(submission)
            .setAuthorizationId(UUID.randomUUID().toString())
            .setTaskId(TASK.toString())
            .setAssetId(UUID.randomUUID().toString())
            .setAssetGeneration(1)
            .build();
        ReviewEvent event = ReviewEvent.newBuilder()
            .setEventId(UUID.randomUUID().toString())
            .setProducer("video-proof")
            .setEventType("video.ready")
            .setSchemaVersion(1)
            .setCorrelationId(submission)
            .setOccurredAt(Timestamps.fromMillis(clock.millis()))
            .setData(ReviewEventData.newBuilder().setVideoReady(ready))
            .build();
        DeliverBatchRequest request = DeliverBatchRequest.newBuilder().addEvents(event).build();
        assertThatThrownBy(() -> client.deliverBatch(request))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.UNAVAILABLE));
        assertThat(review.first).isEqualTo(request);
        assertThat(review.repeat).isNull();
        assertThat(client.deliverBatch(request).getResultsList()).containsExactly(DeliveryResult.newBuilder()
            .setEventId(event.getEventId()).setStatus(DeliveryStatus.ACCEPTED).build());
        assertThat(review.repeat).isEqualTo(request);
    }

    /** Имитирует потерю ответа после приёма пачки и подтверждение повтора с тем же идентификатором. */
    private static final class ReviewStub extends VideoReviewEventsGrpc.VideoReviewEventsImplBase {
        private volatile DeliverBatchRequest first;
        private volatile DeliverBatchRequest repeat;

        @Override
        public void deliverBatch(DeliverBatchRequest request, StreamObserver<DeliverBatchResponse> observer) {
            if (first == null) {
                first = request;
                observer.onError(Status.UNAVAILABLE.asRuntimeException());
                return;
            }
            repeat = request;
            observer.onNext(DeliverBatchResponse.newBuilder()
                .addResults(DeliveryResult.newBuilder().setEventId(request.getEvents(0).getEventId())
                    .setStatus(DeliveryStatus.ACCEPTED))
                .build());
            observer.onCompleted();
        }
    }

    @Test
    void beginUsesOneThreeSecondDeadlineAndPreservesTransportStatus() {
        BeginProofUploadRequest request = BeginProofUploadRequest.newBuilder()
            .setOperationId(UUID.randomUUID().toString()).setSubmissionId(UUID.randomUUID().toString())
            .setUserId(PLAYER.toString()).setTaskId(TASK.toString()).build();
        BeginProofUploadResponse response = client.beginProofUpload(request, null);
        assertThat(response.getOperationId()).isEqualTo(request.getOperationId());
        assertThat(response.getOutcome()).isEqualTo(BeginProofUploadOutcome.TASK_DEADLINE_PASSED);
        assertThat(challenge.beginRequest).isEqualTo(request);
        assertThat(challenge.calls.get()).isOne();

        challenge.status = Status.DEADLINE_EXCEEDED;
        assertThatThrownBy(() -> client.beginProofUpload(request, null))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.DEADLINE_EXCEEDED));
        assertThat(challenge.remainingMillis).isBetween(2500L, 3000L);
        assertThat(challenge.calls.get()).isEqualTo(2);
    }

    @Test
    void beginRespectsRemainingBudgetAndSkipsExpiredRequest() {
        BeginProofUploadRequest request = BeginProofUploadRequest.newBuilder()
            .setOperationId(UUID.randomUUID().toString()).setSubmissionId(UUID.randomUUID().toString())
            .setUserId(PLAYER.toString()).setTaskId(TASK.toString()).build();
        client.beginProofUpload(request, null);
        client.beginProofUpload(request, clock.millis() + 7000);
        assertThat(challenge.remainingMillis).isBetween(2500L, 3000L);
        client.beginProofUpload(request, clock.millis() + 500);
        assertThat(challenge.remainingMillis).isBetween(1L, 500L);
        assertThatThrownBy(() -> client.beginProofUpload(request, clock.millis()))
            .isInstanceOf(ChallengeUnavailableException.class);
        assertThat(challenge.calls.get()).isEqualTo(3);
    }

    @Test
    void sendsOnlyPlayerAndTaskOnceWithinConfiguredLimit() {
        assertThat(client.checkTaskAccess(PLAYER, TASK, clock.millis() + 7000)).isEqualTo(ALLOWED);
        assertThat(challenge.request.getUserId()).isEqualTo(PLAYER.toString());
        assertThat(challenge.request.getTaskId()).isEqualTo(TASK.toString());
        assertThat(challenge.remainingMillis).isBetween(1L, 3000L);
        assertThat(challenge.calls.get()).isOne();
    }

    @ParameterizedTest
    @EnumSource(value = TaskAccessDecision.class, names = {"UNAVAILABLE", "DEADLINE_PASSED"})
    void preservesBusinessDecision(TaskAccessDecision decision) {
        challenge.reply = ALLOWED.toBuilder().clearDeadlineAt().clearChallengeId().setDecision(decision).build();
        assertThat(client.checkTaskAccess(PLAYER, TASK, null).getDecision()).isEqualTo(decision);
    }

    @Test
    void preparationChecksChallengeIdPresenceWithoutParsingIt() {
        challenge.reply = ALLOWED.toBuilder().setChallengeId("unused-in-preparation").build();

        assertThat(client.checkTaskAccess(PLAYER, TASK, null)).isEqualTo(challenge.reply);
    }

    @Test
    void mapsOnlyNotFoundToMissingTask() {
        challenge.status = Status.NOT_FOUND;
        assertThatThrownBy(() -> client.checkTaskAccess(PLAYER, TASK, null))
            .isInstanceOf(TaskNotFoundException.class);
        assertThat(challenge.calls.get()).isOne();
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"UNAVAILABLE", "PERMISSION_DENIED", "UNAUTHENTICATED",
        "INVALID_ARGUMENT", "INTERNAL", "DEADLINE_EXCEEDED"})
    void technicalFailureDoesNotRetry(Status.Code code) {
        challenge.status = code.toStatus().withDescription("internal test detail");
        assertThatThrownBy(() -> client.checkTaskAccess(PLAYER, TASK, null))
            .isInstanceOf(ChallengeUnavailableException.class);
        assertThat(challenge.calls.get()).isOne();
    }

    @Test
    void acceptsBothProtobufTimestampLimits() {
        challenge.reply = ALLOWED.toBuilder()
            .setServerTime(Timestamps.MIN_VALUE)
            .setDeadlineAt(Timestamps.MAX_VALUE)
            .build();

        assertThat(client.checkTaskAccess(PLAYER, TASK, null)).isEqualTo(challenge.reply);
    }

    @ParameterizedTest
    @MethodSource("invalidReplies")
    void rejectsMalformedReply(CheckTaskAccessResponse reply) {
        challenge.reply = reply;
        assertThatThrownBy(() -> client.checkTaskAccess(PLAYER, TASK, null))
            .isInstanceOf(ChallengeUnavailableException.class);
        assertThat(challenge.calls.get()).isOne();
    }

    /** Повреждает по одному условию успешного RPC. */
    private static List<CheckTaskAccessResponse> invalidReplies() {
        long beforeMin = Timestamps.MIN_VALUE.getSeconds() - 1;
        long afterMax = Timestamps.MAX_VALUE.getSeconds() + 1;
        return List.of(
            ALLOWED.toBuilder().setDecision(TaskAccessDecision.UNAVAILABLE)
                .clearChallengeId().clearDeadlineAt().setServerTime(Timestamp.newBuilder().setNanos(-1)).build(),
            ALLOWED.toBuilder().setDeadlineAt(Timestamps.MIN_VALUE).build(),
            ALLOWED.toBuilder().clearDecision().build(),
            ALLOWED.toBuilder().setDecisionValue(99).build(),
            ALLOWED.toBuilder().clearServerTime().build(),
            ALLOWED.toBuilder().clearDeadlineAt().build(),
            ALLOWED.toBuilder().clearChallengeId().build(),
            ALLOWED.toBuilder().setDecision(TaskAccessDecision.UNAVAILABLE).clearDeadlineAt().build(),
            ALLOWED.toBuilder().setDeadlineAt(ALLOWED.getServerTime()).build(),
            ALLOWED.toBuilder().setServerTime(Timestamp.newBuilder().setNanos(-1)).build(),
            ALLOWED.toBuilder().setServerTime(Timestamp.newBuilder().setNanos(1_000_000_000)).build(),
            ALLOWED.toBuilder().setServerTime(Timestamp.newBuilder().setSeconds(beforeMin)).build(),
            ALLOWED.toBuilder().setDeadlineAt(Timestamp.newBuilder().setSeconds(afterMax)).build(),
            ALLOWED.toBuilder().setDecision(TaskAccessDecision.UNAVAILABLE).build()
        );
    }

    @Test
    void expiredBudgetPreventsCallAndShortBudgetLimitsAnUnansweredCall() {
        assertThatThrownBy(() -> client.checkTaskAccess(PLAYER, TASK, clock.millis()))
            .isInstanceOf(ChallengeUnavailableException.class);
        assertThat(challenge.calls.get()).isZero();

        client.checkTaskAccess(PLAYER, TASK, null);
        challenge.reply = null;
        assertThatThrownBy(() -> client.checkTaskAccess(PLAYER, TASK, clock.millis() + 500))
            .isInstanceOf(ChallengeUnavailableException.class)
            .cause().isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.DEADLINE_EXCEEDED));
        assertThat(challenge.remainingMillis).isBetween(1L, 500L);
        assertThat(challenge.calls.get()).isEqualTo(2);
    }

    @Test
    void rejectsWrongServerNameBeforeRpc() throws Exception {
        ChallengeAccessClient wrongHost = clientFor("127.0.0.1");
        try {
            assertThatThrownBy(() -> wrongHost.checkTaskAccess(PLAYER, TASK, null))
                .isInstanceOf(ChallengeUnavailableException.class);
            assertThat(challenge.calls.get()).isZero();
        } finally {
            wrongHost.close();
        }
    }

    /** Тестовый сервер может вернуть ответ, технический статус или дождаться таймаута клиента. */
    private static final class ChallengeStub extends ChallengeTaskAccessServiceGrpc.ChallengeTaskAccessServiceImplBase {

        private final AtomicInteger calls = new AtomicInteger();
        private volatile CheckTaskAccessRequest request;
        private volatile long remainingMillis;
        private volatile CheckTaskAccessResponse reply;
        private volatile Status status;
        private volatile BeginProofUploadRequest beginRequest;

        @Override
        public void beginProofUpload(BeginProofUploadRequest input, StreamObserver<BeginProofUploadResponse> observer) {
            calls.incrementAndGet();
            beginRequest = input;
            remainingMillis = Context.current().getDeadline().timeRemaining(TimeUnit.MILLISECONDS);
            if (status == null) {
                observer.onNext(BeginProofUploadResponse.newBuilder()
                    .setOperationId(input.getOperationId())
                    .setOutcome(BeginProofUploadOutcome.TASK_DEADLINE_PASSED).build());
                observer.onCompleted();
            }
            // Иначе оставляем запрос без ответа до настоящего клиентского таймаута.
        }

        @Override
        public void checkTaskAccess(CheckTaskAccessRequest input, StreamObserver<CheckTaskAccessResponse> observer) {
            calls.incrementAndGet();
            request = input;
            remainingMillis = Context.current().getDeadline().timeRemaining(TimeUnit.MILLISECONDS);
            if (status != null) {
                observer.onError(status.asRuntimeException());
            } else if (reply != null) {
                observer.onNext(reply);
                observer.onCompleted();
            }
        }
    }

    /** Сохраняет ключ или сертификат только во временном каталоге теста. */
    private void pem(String name, Object value) throws Exception {
        try (JcaPEMWriter writer = new JcaPEMWriter(Files.newBufferedWriter(directory.resolve(name)))) {
            writer.writeObject(value);
        }
    }

    /** Выпускает временный корневой сертификат или сертификат участника с заданным SAN. */
    private static X509Certificate certificate(KeyPair ca, KeyPair key, String name, GeneralName san) throws Exception {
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
            builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(ca.getPrivate())));
    }
}
