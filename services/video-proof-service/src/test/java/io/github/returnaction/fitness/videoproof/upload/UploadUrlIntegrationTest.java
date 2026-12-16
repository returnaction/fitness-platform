package io.github.returnaction.fitness.videoproof.upload;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobCreation;
import io.github.returnaction.fitness.videoproof.upload.repository.projection.VerificationClaim;
import io.github.returnaction.fitness.videoproof.upload.scheduler.UploadDeadlineJob;
import io.github.returnaction.fitness.videoproof.upload.scheduler.UploadVerificationJob;
import io.github.returnaction.fitness.videoproof.upload.service.PartConfirmationService;
import io.github.returnaction.fitness.videoproof.upload.service.PartConfirmationTransactions;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Status;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Verification;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** HTTP на Tomcat, PostgreSQL и обе подписи. Учётные данные S3 временные, запросов к хранилищу нет. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@Import(UploadUrlIntegrationTest.ParallelOperation.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UploadUrlIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-13T16:05:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(3600);
    private static final String ONE = "{\"partNumbers\":[0]}";
    private static final String CONFIRM = "{\"parts\":[{\"partNumber\":0}]}";
    private static final String FIRST_FIVE = """
        {"parts":[{"partNumber":-1},{"partNumber":0},{"partNumber":1},{"partNumber":2},{"partNumber":3}]}
        """;
    private static final String LAST = "{\"parts\":[{\"partNumber\":4}]}";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    @TempDir
    static Path credentials;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", SqlTrace.class::getName);
        Path access = Files.writeString(credentials.resolve("access"), UUID.randomUUID().toString());
        Path secret = Files.writeString(credentials.resolve("secret"), UUID.randomUUID().toString());
        registry.add("video-proof.s3.access-key-file", access::toString);
        registry.add("video-proof.s3.secret-key-file", secret::toString);
    }

    /** Проверяет число и порядок чтений независимо от размера партии. */
    public static class SqlTrace implements StatementInspector {
        static final Queue<String> statements = new ConcurrentLinkedQueue<>();

        @Override
        public String inspect(String sql) {
            statements.add(sql);
            return sql;
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private ChallengeAccessClient challenge;
    @MockitoBean
    private PartVerifier verifier;
    @Autowired
    private UploadDeadlineJob deadlineJob;
    @Autowired
    private UploadVerificationJob verificationJob;
    @Autowired
    private PartConfirmationTransactions transactions;
    @Autowired
    private ProcessingJobCreation processingJobCreation;

    private final HttpClient client = HttpClient.newHttpClient();
    private final UUID user = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();
    private final UUID submission = UUID.randomUUID();
    private KeyPair key;
    private String bearer;

    @BeforeEach
    void prepareAuthorizedUpload() throws Exception {
        when(clock.instant()).thenReturn(NOW);
        jdbc.execute("truncate table trusted_capture_devices, video_proof_outbox cascade");
        bearer = token(user);
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        key = generator.generateKeyPair();
        seed(attempt, device, submission, key.getPublic().getEncoded());
        SqlTrace.statements.clear();
    }

    /** Снимок после обеих транзакций finish. У каждой части свои размер и SHA-256. */
    private void seed(UUID attemptId, UUID deviceId, UUID submissionId, byte[] publicKey) throws Exception {
        jdbc.update("""
            insert into trusted_capture_devices(id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
            values(?, ?, ?, ?, 'ACTIVE', 'STRICT', ?)
            """, deviceId, user, publicKey, digest(publicKey), Timestamp.from(NOW.minusSeconds(120)));
        jdbc.update("""
            insert into video_capture_attempts(id, user_id, challenge_id, task_id, device_id, start_operation_id,
                finish_operation_id, state, max_duration_seconds, fragment_duration_seconds, capture_settings,
                task_deadline_at, started_at, last_activity_at, sealed_at, signed_manifest, pending_submission_id,
                begin_operation_id, version, created_at, updated_at)
            values (?, ?, gen_random_uuid(), gen_random_uuid(), ?, gen_random_uuid(), gen_random_uuid(),
                'UPLOAD_STARTED', 600, 10, '{}', ?, ?, ?, ?, 'manifest', ?, gen_random_uuid(), 10, ?, ?)
            """, attemptId, user, deviceId, Timestamp.from(NOW), Timestamp.from(NOW.minusSeconds(52)),
            Timestamp.from(NOW.minusSeconds(2)), Timestamp.from(NOW.minusSeconds(2)), submissionId,
            Timestamp.from(NOW.minusSeconds(60)), Timestamp.from(NOW.minusSeconds(1)));
        byte[] previous = null;
        for (int i = -1; i < 5; i++) {
            byte[] commitment = digest(("commitment" + i).getBytes(UTF_8));
            jdbc.update("""
                insert into capture_commitments(attempt_id, part_number, size_bytes, duration_ms, sha256,
                    previous_commitment_hash, commitment_hash, signature, received_at)
                values (?, ?, ?, ?, ?, ?, ?, 'signature', ?)
                """, attemptId, i, 100 + i, i == -1 ? 0 : 10000, digest(new byte[100 + i]), previous,
                commitment, Timestamp.from(NOW.minusSeconds(42 - i * 10L)));
            previous = commitment;
        }
        jdbc.update("""
            insert into video_submissions (id, capture_attempt_id, authorization_id, user_id, challenge_id,
                participant_id, task_id, task_snapshot, task_snapshot_version, state, task_deadline_at,
                upload_started_at, upload_deadline_at, version, created_at, updated_at)
            select pending_submission_id, id, gen_random_uuid(), user_id, challenge_id, gen_random_uuid(), task_id,
                   '{}', 1, 'UPLOADING', task_deadline_at, updated_at, task_deadline_at + interval '1 hour', 1,
                   updated_at, updated_at
              from video_capture_attempts where id = ?
            """, attemptId);
    }

    @AfterEach
    void close() {
        client.close();
        verifyNoInteractions(challenge);
    }

    @Test
    void acceptsSharedSignatureVectorsWithContentLengthAndChunkedBody() throws Exception {
        JsonNode examples = json.readTree(Path.of("../../contracts/examples/video-proof-v1/vectors.json").toFile());
        UUID deviceId = UUID.fromString(examples.get("deviceId").asString());
        UUID submissionId = UUID.fromString("f79c0cee-26ac-47a1-933a-8fd6889bbf97");
        seed(UUID.randomUUID(), deviceId, submissionId,
            Base64.getUrlDecoder().decode(examples.get("publicKeySpki").asString()));
        when(verifier.verify(eq(submissionId), anyInt(), nullable(String.class), anyLong(), any(byte[].class),
            eq(NOW.minusSeconds(1)), eq(DEADLINE))).thenReturn(new Verification(Status.MISSING));
        List<Integer> checked = new ArrayList<>();
        for (JsonNode vector : examples.get("vectors")) {
            int operation = vector.get("operation").asInt();
            if (operation == 12 || operation == 13 || operation == 14) {
                URI uri = URI.create("http://127.0.0.1:" + port + vector.get("path").asString());
                byte[] body = vector.get("rawBody").asString().getBytes(UTF_8);
                HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json").header("Authorization", bearer)
                    .header("X-Device-Id", vector.at("/headers/X-Device-Id").asString())
                    .header("X-Device-Signature", vector.at("/headers/X-Device-Signature").asString());
                String method = vector.get("method").asString();
                HttpRequest fixed = request.method(method, HttpRequest.BodyPublishers.ofByteArray(body)).build();
                HttpRequest chunked = request.method(method, HttpRequest.BodyPublishers.ofInputStream(
                    () -> new ByteArrayInputStream(body))).build();
                ok(client.send(fixed, HttpResponse.BodyHandlers.ofString()));
                ok(client.send(chunked, HttpResponse.BodyHandlers.ofString()));
                checked.add(operation);
            }
        }
        assertThat(checked).containsExactlyInAnyOrder(12, 13, 14);
    }

    @Test
    void signsFivePartsIncludingInitWithOneBatchReadAndKeepsTheOriginalDeadline() throws Exception {
        JsonNode response = ok(post("{ \"partNumbers\" : [3,0,-1,1,2] }\n"));
        assertQueries();
        assertThat(response.get("submissionId").asString()).isEqualTo(submission.toString());
        assertThat(response.get("uploadDeadlineAt").asString()).isEqualTo(DEADLINE.toString());
        assertThat(response.get("alreadyConfirmedPartNumbers").size()).isZero();
        JsonNode uploads = response.get("uploads");
        assertThat(uploads.size()).isEqualTo(5);
        for (int i = -1; i < 4; i++) {
            JsonNode upload = uploads.get(i + 1);
            assertThat(upload.get("partNumber").asInt()).isEqualTo(i);
            assertThat(upload.get("expiresAt").asString()).isEqualTo(NOW.plusSeconds(300).toString());
            String suffix = i == -1 ? "init.mp4" : "parts/0000" + i + ".m4s";
            assertThat(URI.create(upload.get("url").asString()).getPath())
                .endsWith("/v1/submissions/" + submission + "/" + suffix);
            JsonNode headers = upload.get("requiredHeaders");
            assertThat(headers.size()).isEqualTo(4);
            assertThat(headers.get("Content-Type").asString()).isEqualTo(i == -1 ? "video/mp4" : "video/iso.segment");
            assertThat(headers.get("Content-Length").asString()).isEqualTo(Integer.toString(100 + i));
            assertThat(headers.get("If-None-Match").asString()).isEqualTo("*");
            assertThat(headers.get("x-amz-checksum-sha256").asString())
                .isEqualTo(Base64.getEncoder().encodeToString(digest(new byte[100 + i])));
        }
        when(clock.instant()).thenReturn(DEADLINE.minusSeconds(40));
        JsonNode repeated = ok(post(ONE));
        assertQueries();
        assertThat(repeated.at("/uploads/0/expiresAt").asString()).isEqualTo(DEADLINE.toString());
        assertThat(jdbc.queryForObject("select count(*) from video_parts where submission_id=?", Integer.class, submission))
            .isZero();
    }

    private void assertQueries() {
        assertThat(SqlTrace.statements).hasSize(3);
        assertThat(SqlTrace.statements.remove()).contains("for share of d");
        assertThat(SqlTrace.statements.remove()).contains("from video_submissions", "for share");
        assertThat(SqlTrace.statements.remove()).contains("from capture_commitments", "left join video_parts");
    }

    @Test
    void excludesConfirmedPartsAndDoesNotReissueWhenEveryRequestedPartIsConfirmed() throws Exception {
        jdbc.update("""
            insert into video_parts(submission_id, part_number, bucket, object_key, object_version, size_bytes, sha256,
                storage_completed_from, storage_completed_to, confirmed_at)
            select ?, c.part_number, 'test', ?, 'version-1', c.size_bytes, c.sha256, ?, ?, ?
              from capture_commitments c where attempt_id = ? and part_number = -1
            """, submission, "v1/submissions/" + submission + "/init.mp4", Timestamp.from(NOW), Timestamp.from(NOW),
            Timestamp.from(NOW), attempt);
        JsonNode mixed = ok(post("{\"partNumbers\":[-1,0]}"));
        assertThat(mixed.at("/alreadyConfirmedPartNumbers/0").asInt()).isEqualTo(-1);
        assertThat(mixed.at("/uploads/0/partNumber").asInt()).isZero();
        assertThat(mixed.get("uploads").size()).isOne();
        JsonNode complete = ok(post("{\"partNumbers\":[-1]}"));
        assertThat(complete.get("uploads").size()).isZero();
        assertThat(complete.at("/alreadyConfirmedPartNumbers/0").asInt()).isEqualTo(-1);
    }

    @Test
    void rejectsWholeBatchOnAnyInvalidNumberOrMalformedBody() throws Exception {
        for (String value : new String[]{"[]", "[0,0]", "[0,5]", "[-2]", "[-1,0,1,2,3,4]", "[0,null]",
            "[\"1\"]", "[0.5]", "[2147483648]", "null", "0"}) {
            error(post("{\"partNumbers\":" + value + "}"), 400, "invalid_request");
        }
        error(post("null"), 400, "invalid_request");
        error(post("{}"), 400, "invalid_request");
        error(post(ONE + "{}"), 400, "invalid_request");
        error(post("{\"partNumbers\":[0],\"partNumbers\":[1]}"), 400, "invalid_request");
        error(post("{\"partNumbers\":[0],\"bucket\":\"another\"}"), 400, "invalid_request");
    }

    @Test
    void verifiesOwnerOriginalRegistrationResourceOperationAndExactRequestBytes() throws Exception {
        String signature = sign(12, submission, ONE);
        error(send(token(UUID.randomUUID()), device, signature, ONE), 404, "submission_not_found");
        error(send(bearer, UUID.randomUUID(), signature, ONE), 409, "device_mismatch");
        error(send(bearer, device, signature + "=", ONE), 400, "invalid_request");
        error(send(bearer, device, signature, ONE + " "), 422, "invalid_device_signature");
        error(send(bearer, device, sign(13, submission, ONE), ONE), 422, "invalid_device_signature");
        error(send(bearer, device, sign(12, UUID.randomUUID(), ONE), ONE), 422, "invalid_device_signature");
        jdbc.update("update trusted_capture_devices set attestation_mode='LOCAL' where id=?", device);
        error(post(ONE), 409, "device_registration_required");
    }

    @Test
    void refusesLinksAfterVerificationStarts() throws Exception {
        jdbc.update("update video_submissions set state='VERIFYING' where id=?", submission);
        when(clock.instant()).thenReturn(DEADLINE);
        error(post(ONE), 409, "invalid_submission_state");
    }

    @Test
    void checksTimeAfterWaitingForSubmission(@Autowired ParallelOperation locks) throws Exception {
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = locks.holdSubmission(submission, worker, () -> post(ONE));
            error(delayed.get(), 409, "upload_deadline_passed");
        }
    }

    @Test
    void observesConcurrentRevocationBeforeIssuingAnyUrl(@Autowired ParallelOperation locks) throws Exception {
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = locks.revoke(device, worker, () -> post(ONE));
            error(delayed.get(), 409, "device_revoked");
        }
    }

    @Test
    void revocationWaitsForAlreadyAuthorizedIssuance(@Autowired ParallelOperation locks) throws Exception {
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Issuance issuance = locks.issueBeforeRevoke(submission, device, workers, () -> post(ONE));
            assertThat(ok(issuance.response().get()).get("uploads").size()).isOne();
            assertThat(issuance.revocation().get()).isOne();
            error(post(ONE), 409, "device_revoked");
        }
    }

    record Issuance(Future<HttpResponse<String>> response, Future<Integer> revocation) {
    }

    /** Ожидает фактическую блокировку второго соединения по данным PostgreSQL. */
    @TestComponent
    @RequiredArgsConstructor
    static class ParallelOperation {
        private final JdbcTemplate jdbc;
        private final Clock clock;

        /** Другое соединение должно закончить подбор, пока строка передачи ещё занята. */
        @Transactional
        public List<VerificationClaim> claimAroundLock(UUID id, ExecutorService worker,
                                                       PartConfirmationTransactions transactions) throws Exception {
            jdbc.queryForObject("select id from video_submissions where id=? for update", UUID.class, id);
            return worker.submit(transactions::claim).get(5, TimeUnit.SECONDS);
        }

        /** Выдача уже держит регистрацию и ждёт передачу. Отзыв должен ждать эту выдачу. */
        @Transactional
        public Issuance issueBeforeRevoke(UUID submission, UUID device, ExecutorService workers,
                                          Callable<HttpResponse<String>> request) {
            jdbc.queryForObject("select id from video_submissions where id=? for update", UUID.class, submission);
            Future<HttpResponse<String>> response = submitAndWait(workers, request);
            Future<Integer> revocation = workers.submit(() -> jdbc.update(
                "update trusted_capture_devices set status='REVOKED', revoked_at=? where id=?",
                Timestamp.from(NOW), device));
            await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() -> jdbc.queryForObject("""
                select exists(select from pg_locks issuance, pg_locks revocation
                               where not issuance.granted and not revocation.granted
                                 and pg_backend_pid() = any(pg_blocking_pids(issuance.pid))
                                 and issuance.pid = any(pg_blocking_pids(revocation.pid)))
                """, Boolean.class));
            return new Issuance(response, revocation);
        }

        @Transactional
        public Future<HttpResponse<String>> revoke(UUID device, ExecutorService worker,
                                                   Callable<HttpResponse<String>> request) {
            jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=? where id=?",
                Timestamp.from(NOW), device);
            return submitAndWait(worker, request);
        }

        @Transactional
        public Future<HttpResponse<String>> holdSubmission(UUID submission, ExecutorService worker,
                                                           Callable<HttpResponse<String>> request) {
            jdbc.queryForObject("select id from video_submissions where id=? for update", UUID.class, submission);
            Future<HttpResponse<String>> result = submitAndWait(worker, request);
            when(clock.instant()).thenReturn(DEADLINE);
            return result;
        }

        private Future<HttpResponse<String>> submitAndWait(ExecutorService worker, Callable<HttpResponse<String>> request) {
            Future<HttpResponse<String>> result = worker.submit(request);
            await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() -> jdbc.queryForObject("""
                select exists(select from pg_locks where locktype='transactionid' and not granted
                              and pg_backend_pid() = any(pg_blocking_pids(pid)))
                """, Boolean.class));
            return result;
        }
    }

    @Test
    void rejectsMalformedOrUnownedConfirmationsBeforeAnyStorageAccess() throws Exception {
        for (String value : new String[]{"[]", "[{}]", "[null]", "[{\"partNumber\":null}]",
            "[{\"partNumber\":\"1\"}]", "[{\"partNumber\":0.0}]", "[{\"partNumber\":0,\"partNumber\":1}]",
            "[{\"partNumber\":0,\"versionId\":null}]", "[{\"partNumber\":0,\"versionId\":3}]",
            "[{\"partNumber\":0,\"versionId\":\" \"}]", "[{\"partNumber\":0,\"objectKey\":\"other\"}]",
            "[{\"partNumber\":0},{\"partNumber\":0,\"versionId\":\"v2\"}]", "[{\"partNumber\":0},{\"partNumber\":5}]"}) {
            error(confirm("{\"parts\":" + value + "}"), 400, "invalid_request");
        }
        error(confirm(FIRST_FIVE.replace("]", ",{\"partNumber\":4}]")), 400, "invalid_request");
        String signature = sign(13, submission, CONFIRM);
        error(send("confirm-parts", token(UUID.randomUUID()), device, signature, CONFIRM), 404, "submission_not_found");
        error(send("confirm-parts", bearer, UUID.randomUUID(), signature, CONFIRM), 409, "device_mismatch");
        error(send("confirm-parts", bearer, device, signature, CONFIRM + " "), 422, "invalid_device_signature");
        error(send("confirm-parts", bearer, device, sign(12, submission, CONFIRM), CONFIRM), 422, "invalid_device_signature");
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=? where id=?", Timestamp.from(NOW), device);
        error(confirm(CONFIRM), 409, "device_revoked");
        verifyNoInteractions(verifier);
        assertThat(storedParts()).isZero();
    }

    @Test
    void keepsIndependentResultsAndDoesNotSignAgainForAConfirmedVersion() throws Exception {
        when(verification()).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            int number = call.getArgument(1);
            assertThat((long) call.getArgument(3)).isEqualTo(100L + number);
            assertThat((byte[]) call.getArgument(4)).isEqualTo(digest(new byte[100 + number]));
            if (number == 0) {
                assertThat((String) call.getArgument(2)).isEqualTo("hint");
            }
            return switch (number) {
                case 0 -> new Verification(Status.MISSING);
                case 1 -> new Verification(Status.VERIFYING);
                case 2 -> new Verification(Status.CONFLICT);
                default -> confirmed(number);
            };
        });
        JsonNode response = ok(confirm(FIRST_FIVE.replace("{\"partNumber\":0}", "{\"partNumber\":0,\"versionId\":\"hint\"}")));
        assertThat(response.get("status").asString()).isEqualTo("UPLOADING");
        assertThat(response.get("totalBytes").asLong()).isEqualTo(609);
        assertThat(response.get("totalParts").asInt()).isEqualTo(6);
        assertThat(response.get("confirmedBytes").asLong()).isEqualTo(202);
        assertThat(response.get("confirmedParts").asInt()).isEqualTo(2);
        assertThat(response.get("results").values().stream().map(node -> node.get("status").asString()).toList())
            .containsExactly("CONFIRMED", "MISSING", "VERIFYING", "CONFLICT", "CONFIRMED");
        assertThat(storedParts()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select object_version from video_parts where submission_id=? and part_number=-1",
            String.class, submission)).isEqualTo("verified--1");
        JsonNode retry = ok(post("{\"partNumbers\":[-1,0,1,2,3]}"));
        assertThat(retry.get("alreadyConfirmedPartNumbers").toString()).isEqualTo("[-1,3]");
        assertThat(retry.get("uploads").size()).isEqualTo(3);
    }

    @Test
    void confirmsReadyPartsWithinOneBudgetAndRetriesOnlyTheSlowPart() throws Exception {
        CountDownLatch started = new CountDownLatch(5);
        CountDownLatch release = new CountDownLatch(1);
        when(verification()).thenAnswer(call -> {
            int number = call.getArgument(1);
            started.countDown();
            assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
            if (number == 0) {
                release.await(12, TimeUnit.SECONDS);
            }
            return confirmed(number);
        });
        try {
            long start = System.nanoTime();
            JsonNode response = ok(confirm(FIRST_FIVE));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(7));
            assertThat(response.at("/results/1/status").asString()).isEqualTo("VERIFYING");
            assertThat(response.get("confirmedParts").asInt()).isEqualTo(4);
            assertThat(response.get("confirmedBytes").asLong()).isEqualTo(405);
            assertThat(storedParts()).isEqualTo(4);
        } finally {
            release.countDown();
        }
        // У повторной партии осталась только одна проверка S3.
        clearInvocations(verifier);
        assertThat(ok(confirm(FIRST_FIVE)).get("confirmedBytes").asLong()).isEqualTo(505);
        org.mockito.Mockito.verify(verifier).verify(eq(submission), eq(0), nullable(String.class),
            anyLong(), any(byte[].class), eq(NOW.minusSeconds(1)), eq(DEADLINE));
        org.mockito.Mockito.verifyNoMoreInteractions(verifier);
    }

    @Test
    void serializesFinalConfirmationWithBackgroundVerificationAndDoesNotRecount(
            @Autowired PartConfirmationService partConfirmationService) throws Exception {
        CyclicBarrier simultaneous = new CyclicBarrier(2);
        when(verification()).thenAnswer(call -> {
            int number = call.getArgument(1);
            if (number == 4) {
                simultaneous.await(8, TimeUnit.SECONDS);
            }
            return confirmed(number);
        });
        assertThat(ok(confirm(FIRST_FIVE)).get("confirmedBytes").asLong()).isEqualTo(505);
        assertThat(SqlTrace.statements).hasSize(11);
        assertNoJob();
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            // Проверяем исключения самой сверки. Планировщик логирует сбой и продолжает партию.
            VerificationClaim claim = transactions.claim().getFirst();
            Future<?> background = worker.submit(() -> partConfirmationService.reconcile(claim));
            JsonNode last = ok(confirm(LAST));
            background.get(10, TimeUnit.SECONDS);
            assertThat(last.get("status").asString()).isEqualTo("UPLOADED");
            assertThat(last.get("confirmedBytes").asLong()).isEqualTo(609);
            assertThat(last.get("confirmedParts").asInt()).isEqualTo(6);
        }
        UUID jobId = pendingJob();
        clearInvocations(verifier);
        SqlTrace.statements.clear();
        JsonNode replay = ok(confirm("{\"parts\":[{\"partNumber\":4,\"versionId\":\"another\"}]}"));
        assertThat(SqlTrace.statements).hasSize(5);
        assertThat(pendingJob()).isEqualTo(jobId);
        assertThat(replay.at("/results/0/status").asString()).isEqualTo("CONFIRMED");
        assertThat(replay.get("confirmedBytes").asLong()).isEqualTo(609);
        verifyNoInteractions(verifier);
        assertThat(storedParts()).isEqualTo(6);
        assertThat(jdbc.queryForObject("select object_version from video_parts where submission_id=? and part_number=4",
            String.class, submission)).isEqualTo("verified-4");
        assertThat(jdbc.queryForObject("select version from video_submissions where id=?", Long.class, submission))
            .isEqualTo(4L);
        assertThat(jdbc.queryForObject("select state from video_capture_attempts where id=?", String.class, attempt))
            .isEqualTo("COMPLETED");
    }

    /** Отдельный контекст и пул соединений на той же одноразовой PostgreSQL. */
    @TestPropertySource(properties = "spring.application.name=video-proof-second")
    static class SecondInstance extends UploadUrlIntegrationTest {}

    /** Второй планировщик не дублирует сверку, а клиент может завершить передачу во время ожидания S3. */
    @Test
    void clientCompletesWhileAnotherInstanceIsCheckingTheLastPart() throws Exception {
        TestContext second = new TestContextManager(SecondInstance.class).getTestContext();
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            ApplicationContext context = second.getApplicationContext();
            assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isNotSameAs(jdbc.getDataSource());
            when(context.getBean(Clock.class).instant()).thenReturn(DEADLINE);
            PartVerifier otherVerifier = context.getBean(PartVerifier.class);
            CountDownLatch checking = new CountDownLatch(1);
            CountDownLatch uploaded = new CountDownLatch(1);
            CountDownLatch checked = new CountDownLatch(1);
            when(otherVerifier.verify(eq(submission), eq(4), nullable(String.class), eq(104L), any(byte[].class),
                eq(NOW.minusSeconds(1)), eq(DEADLINE))).thenAnswer(call -> {
                    checking.countDown();
                    if (uploaded.await(8, TimeUnit.SECONDS)) {
                        checked.countDown();
                    }
                    return confirmed(4);
                });
            when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
            ok(confirm(FIRST_FIVE));
            clearInvocations(verifier);
            when(clock.instant()).thenReturn(DEADLINE);
            deadlineJob.expire();
            Future<?> background = worker.submit(context.getBean(UploadVerificationJob.class)::verify);
            try {
                assertThat(checking.await(8, TimeUnit.SECONDS)).isTrue();
                verificationJob.verify();
                verifyNoInteractions(verifier);
                assertThat(nextVerification()).isEqualTo(DEADLINE.plusSeconds(30));
                assertThat(ok(confirm(LAST)).get("status").asString()).isEqualTo("UPLOADED");
            } finally {
                uploaded.countDown();
            }
            background.get(10, TimeUnit.SECONDS);
            assertThat(checked.getCount()).isZero();
            assertThat(nextVerification()).isNull();
            assertThat(pendingJob()).isNotNull();
            assertThat(storedParts()).isEqualTo(6);
            assertThat(read().get("confirmedBytes").asLong()).isEqualTo(609);
            assertThat(jdbc.queryForObject("""
                select count(*) from video_submissions s join video_capture_attempts a on a.id=s.capture_attempt_id
                 where s.id=? and s.state='UPLOADED' and s.version=4 and a.state='COMPLETED' and a.version=11
                """, Integer.class, submission)).isOne();
        } finally {
            second.markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
        }
    }

    @Test
    void revocationDuringStorageCheckPreventsOnlyClientWrite() throws Exception {
        when(verification()).thenAnswer(call -> {
            jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=? where id=?", Timestamp.from(NOW), device);
            return confirmed(0);
        }).thenAnswer(call -> call.<Integer>getArgument(1) == 0 ? confirmed(0) : new Verification(Status.VERIFYING));
        error(confirm(CONFIRM), 409, "device_revoked");
        assertThat(storedParts()).isZero();
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        verificationJob.verify();
        assertThat(storedParts()).isOne();
    }

    @Test
    void missingBeforeLockWaitDoesNotProveFailureAtDeadline(@Autowired ParallelOperation locks) throws Exception {
        when(verification()).thenReturn(new Verification(Status.MISSING));
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = locks.holdSubmission(submission, worker, () -> confirm(CONFIRM));
            assertThat(ok(delayed.get()).get("status").asString()).isEqualTo("VERIFYING");
        }
        assertThat(storedParts()).isZero();
        assertThat(jdbc.queryForObject("select state from video_capture_attempts where id=?", String.class, attempt))
            .isEqualTo("UPLOAD_STARTED");
    }

    @ParameterizedTest
    @CsvSource({"LATE, UPLOAD_DEADLINE_PASSED", "INTEGRITY_FAILURE, INTEGRITY_CHECK_FAILED"})
    void commitsBothFailuresAndVerifiedPartsBeforeReturningConflict(Status proof, String reason) throws Exception {
        if (proof == Status.LATE) {
            when(clock.instant()).thenReturn(DEADLINE.plusSeconds(5));
        }
        when(verification()).thenAnswer(call -> {
            int number = call.getArgument(1);
            return number == 0 ? new Verification(proof) : confirmed(number);
        });
        error(confirm(FIRST_FIVE), 409, "invalid_submission_state");
        assertThat(storedParts()).isEqualTo(4);
        processingJobCreation.backfill();
        assertNoJob();
        assertThat(jdbc.queryForObject("""
            select count(*) from video_submissions s join video_capture_attempts a on a.id=s.capture_attempt_id
             where s.id=? and s.state='FAILED' and a.state='FAILED' and s.failure_code=? and a.failure_code=?
            """, Integer.class, submission, reason, reason)).isOne();
        clearInvocations(verifier);
        error(confirm(CONFIRM), 409, "invalid_submission_state");
        verifyNoInteractions(verifier);
        assertDeadlineEvents(proof == Status.LATE ? 1 : 0);
    }

    /** Сверяет все передаваемые поля, включая разрешение, и отсутствие событий по другим причинам. */
    private void assertDeadlineEvents(int expected) {
        assertThat(jdbc.queryForObject("select count(*) from video_proof_outbox", Integer.class)).isEqualTo(expected);
        assertThat(jdbc.queryForObject("""
            select count(*) from video_proof_outbox o join video_submissions s on s.id = o.aggregate_id
             where s.id = ? and o.event_type = 'video.upload_failed' and o.schema_version = 1
               and o.created_at = s.failed_at and o.published_at is null
               and o.payload = jsonb_build_object('submissionId', s.id, 'authorizationId', s.authorization_id,
                   'taskId', s.task_id, 'failureCode', 'UPLOAD_DEADLINE_PASSED')
            """, Integer.class, submission)).isEqualTo(expected);
    }

    @Test
    void rollsBackBothFailuresWhenOutboxFails() throws Exception {
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(5));
        when(verification()).thenReturn(new Verification(Status.LATE));
        jdbc.execute("alter table video_proof_outbox add constraint reject_event check (false)");
        try {
            error(confirm(CONFIRM), 503, "service_unavailable");
            assertThat(jdbc.queryForObject("select state from video_submissions where id=?", String.class, submission))
                .isEqualTo("UPLOADING");
            assertThat(jdbc.queryForObject("select state from video_capture_attempts where id=?", String.class, attempt))
                .isEqualTo("UPLOAD_STARTED");
            assertDeadlineEvents(0);
        } finally {
            jdbc.execute("alter table video_proof_outbox drop constraint reject_event");
        }
        error(confirm(CONFIRM), 409, "invalid_submission_state");
        assertDeadlineEvents(1);
    }

    @ParameterizedTest
    @CsvSource({"video_capture_attempts, update", "video_processing_jobs, insert"})
    void rollsBackWholeConfirmationWhenCompletionIsSuppressed(String table, String operation) throws Exception {
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        ok(confirm(FIRST_FIVE));
        jdbc.execute("""
            create function prevent_completion() returns trigger language plpgsql as
            $$ begin return null; end $$
            """);
        jdbc.execute("create trigger prevent_completion before " + operation + " on " + table
            + " for each row execute function prevent_completion()");
        try {
            error(confirm(LAST), 503, "service_unavailable");
            assertThat(storedParts()).isEqualTo(5);
            assertThat(jdbc.queryForObject("select state from video_submissions where id=?", String.class, submission))
                .isEqualTo("UPLOADING");
            assertThat(jdbc.queryForObject("select state from video_capture_attempts where id=?", String.class, attempt))
                .isEqualTo("UPLOAD_STARTED");
            assertNoJob();
        } finally {
            jdbc.execute("drop trigger prevent_completion on " + table);
            jdbc.execute("drop function prevent_completion()");
        }
        assertThat(ok(confirm(LAST)).get("status").asString()).isEqualTo("UPLOADED");
        assertThat(pendingJob()).isNotNull();
    }

    @Test
    void restoresLegacyUploadOnStartupAndPreservesTheJobOnRepeatedBackfill() throws Exception {
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        ok(confirm(FIRST_FIVE));
        processingJobCreation.backfill();
        assertNoJob();
        ok(confirm(LAST));
        // Воспроизводим данные 029 после подтверждения до появления таблицы задач.
        assertThat(jdbc.update("delete from video_processing_jobs where submission_id=?", submission)).isOne();
        assertThat(read().get("status").asString()).isEqualTo("UPLOADED");
        assertNoJob();
        TestContext second = new TestContextManager(SecondInstance.class).getTestContext();
        try {
            second.getApplicationContext();
            UUID jobId = pendingJob();
            processingJobCreation.backfill();
            assertThat(pendingJob()).isEqualTo(jobId);
        } finally {
            second.markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
        }
    }

    @Test
    void backfillSkipsAnUploadWithAnAcceptedAsset() throws Exception {
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        ok(confirm(FIRST_FIVE));
        ok(confirm(LAST));
        UUID jobId = pendingJob();
        jdbc.update("""
            insert into video_assets (id, submission_id, object_key, object_version, size_bytes, sha256,
                                      duration_ms, created_at)
            values (?, ?, ?, 'v1', 609, ?, 50000, now())
            """, UUID.randomUUID(), submission, "v1/playback/" + jobId + "/1.mp4", new byte[32]);
        jdbc.update("delete from video_processing_jobs where id=?", jobId);
        processingJobCreation.backfill();
        assertNoJob();
    }

    @Test
    void restoresTwoBatchesWithOneReadAfterLostRepliesIncludingRevokedDevice() throws Exception {
        when(verification()).thenAnswer(call -> {
            assertThat((String) call.getArgument(2)).isNull();
            return confirmed(call.getArgument(1));
        });
        ok(confirm(FIRST_FIVE));
        clearInvocations(verifier);
        SqlTrace.statements.clear();
        JsonNode progress = read();
        assertThat(progress.size()).isEqualTo(12);
        assertThat(progress.get("submissionId").asString()).isEqualTo(submission.toString());
        assertThat(progress.get("status").asString()).isEqualTo("UPLOADING");
        assertThat(progress.get("serverTime").asString()).isEqualTo(NOW.toString());
        assertThat(progress.get("uploadDeadlineAt").asString()).isEqualTo(DEADLINE.toString());
        assertThat(progress.get("maxPartsPerRequest").asInt()).isEqualTo(5);
        assertThat(progress.get("confirmedPartNumbers").toString()).isEqualTo("[-1,0,1,2,3]");
        assertThat(progress.get("unconfirmedPartNumbers").toString()).isEqualTo("[4]");
        assertThat(progress.get("totalBytes").asLong()).isEqualTo(609);
        assertThat(progress.get("confirmedBytes").asLong()).isEqualTo(505);
        assertThat(progress.get("totalParts").asInt()).isEqualTo(6);
        assertThat(progress.get("confirmedParts").asInt()).isEqualTo(5);
        assertThat(progress.get("failureCode").isNull()).isTrue();
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=? where id=?", Timestamp.from(NOW), device);
        assertThat(read()).isEqualTo(progress);
        assertThat(SqlTrace.statements).hasSize(2).allMatch(sql -> sql.contains("left join video_parts")
            && sql.contains("order by c.part_number") && !sql.contains("for update"));
        verifyNoInteractions(verifier);
    }

    @Test
    void readRequiresOriginalRegistrationOwnerResourceAndSignatureForEmptyBody() throws Exception {
        String signature = sign(14, submission, "");
        error(read(token(UUID.randomUUID()), device, signature), 404, "submission_not_found");
        error(read(bearer, UUID.randomUUID(), signature), 409, "device_mismatch");
        error(read(bearer, device, sign(11, submission, "")), 422, "invalid_device_signature");
        error(read(bearer, device, sign(14, UUID.randomUUID(), "")), 422, "invalid_device_signature");
        error(read(bearer, device, sign(14, submission, "{}")), 422, "invalid_device_signature");
        when(clock.instant()).thenReturn(DEADLINE);
        assertThat(read().get("status").asString()).isEqualTo("UPLOADING");
        error(post(ONE), 409, "upload_deadline_passed");
        verifyNoInteractions(verifier);
    }

    @Test
    void verifiesTheLastLostConfirmationAfterDeadlineWithoutThePhone(@Autowired ScheduledTaskHolder tasks)
            throws Exception {
        for (String method : List.of(UploadDeadlineJob.class.getName() + ".expire",
                UploadVerificationJob.class.getName() + ".verify")) {
            assertThat(tasks.getScheduledTasks()).filteredOn(task -> method.equals(task.toString()))
                .singleElement().satisfies(scheduled -> assertThat(((FixedDelayTask) scheduled.getTask())
                    .getIntervalDuration()).isEqualTo(Duration.ofSeconds(30)));
        }
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        ok(confirm(FIRST_FIVE));
        when(clock.instant()).thenReturn(DEADLINE.minusNanos(1));
        deadlineJob.expire();
        verificationJob.verify();
        assertThat(read().get("status").asString()).isEqualTo("UPLOADING");
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        assertThat(read().get("status").asString()).isEqualTo("VERIFYING");
        processingJobCreation.backfill();
        assertNoJob();
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(120));
        clearInvocations(verifier);
        when(verification()).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat((int) call.getArgument(1)).isEqualTo(4);
            assertThat((String) call.getArgument(2)).isNull();
            Instant delivered = DEADLINE.minusSeconds(2);
            return Verification.measured("test", submission + "/4", "v4", delivered, delivered, DEADLINE);
        });
        SqlTrace.statements.clear();
        verificationJob.verify();
        assertThat(SqlTrace.statements).hasSize(8);
        assertThat(SqlTrace.statements).last().asString().contains("insert into video_processing_jobs");
        assertThat(pendingJob()).isNotNull();
        assertThat(read().get("status").asString()).isEqualTo("UPLOADED");
        assertThat(read().get("confirmedBytes").asLong()).isEqualTo(609);
        assertDeadlineEvents(0);
        assertThat(jdbc.queryForObject("select storage_completed_to from video_parts where submission_id=? and part_number=4",
            Timestamp.class, submission).toInstant()).isEqualTo(DEADLINE.minusSeconds(2));
        assertThat(nextVerification()).isNull();
        assertThat(transactions.claim()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"0,0,FAILED", "1,2,FAILED", "-500,500,VERIFYING", "1,-1,VERIFYING"})
    void distinguishesLateInitFromUncertainOrContradictoryEvidence(long fromMillis, long toMillis,
                                                                   String state) throws Exception {
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(120));
        deadlineJob.expire();
        when(verification()).thenAnswer(call -> {
            int number = call.getArgument(1);
            return number == -1 ? Verification.measured("test", submission + "/init", "init-version",
                DEADLINE.plusMillis(fromMillis), DEADLINE.plusMillis(toMillis), DEADLINE) : confirmed(number);
        });
        verificationJob.verify();
        JsonNode result = read();
        assertThat(result.get("status").asString()).isEqualTo(state);
        assertThat(result.get("unconfirmedPartNumbers").toString()).isEqualTo("[-1]");
        assertThat(storedParts()).isEqualTo(5);
        assertNoJob();
        assertDeadlineEvents(state.equals("FAILED") ? 1 : 0);
        if (state.equals("FAILED")) {
            assertThat(result.get("failureCode").asString()).isEqualTo("UPLOAD_DEADLINE_PASSED");
            assertThat(nextVerification()).isNull();
            assertThat(jdbc.queryForObject("select failure_code from video_capture_attempts where id=? and state='FAILED'",
                String.class, attempt)).isEqualTo("UPLOAD_DEADLINE_PASSED");
        } else {
            assertThat(result.get("failureCode").isNull()).isTrue();
            assertThat(nextVerification()).isNotNull();
        }
        error(post(ONE), 409, "invalid_submission_state");
    }

    @Test
    void skipsLockedTransferAndBoundsTheClaimWithoutWaitingForTheOtherInstance(
            @Autowired ParallelOperation locks) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        List<UUID> others = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (UUID id : others) {
            seed(UUID.randomUUID(), UUID.randomUUID(), id, generator.generateKeyPair().getPublic().getEncoded());
        }
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            List<VerificationClaim> claims = locks.claimAroundLock(submission, worker, transactions);
            assertThat(claims).hasSize(2).extracting(VerificationClaim::getSubmissionId)
                .doesNotContain(submission).doesNotHaveDuplicates();
            List<VerificationClaim> remaining = transactions.claim();
            assertThat(remaining).hasSize(2).extracting(VerificationClaim::getSubmissionId).contains(submission);
            assertThat(transactions.claim()).isEmpty();
        }
        verifyNoInteractions(verifier);
    }

    @Test
    void anotherInstanceTakesOverAfterCrashAndOnlyCurrentClaimCanPostpone() throws Exception {
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        VerificationClaim first = transactions.claim().getFirst();
        assertThat(first.getNextVerificationAt()).isEqualTo(DEADLINE.plusSeconds(30));
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(30).minusMillis(1));
        assertThat(transactions.claim()).isEmpty();
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(30));
        VerificationClaim second = transactions.claim().getFirst();
        assertThat(second.getVersion()).isEqualTo(first.getVersion());
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(45));
        Map<Integer, Verification> uncertain = Map.of(-1, new Verification(Status.VERIFYING));
        transactions.saveBackground(first, uncertain);
        assertThat(nextVerification()).isEqualTo(DEADLINE.plusSeconds(60));
        transactions.saveBackground(second, uncertain);
        assertThat(nextVerification()).isEqualTo(DEADLINE.plusSeconds(120));
        when(clock.instant()).thenReturn(nextVerification());
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        verificationJob.verify();
        assertThat(read().get("status").asString()).isEqualTo("UPLOADED");
        assertThat(nextVerification()).isNull();
    }

    @Test
    void slowFirstVerificationCanCompleteAfterReclaimAndLateResultCannotOverwriteIt() throws Exception {
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        ok(confirm(FIRST_FIVE));
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        VerificationClaim first = transactions.claim().getFirst();
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(30));
        VerificationClaim second = transactions.claim().getFirst();
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(45));
        transactions.saveBackground(first, Map.of(4, confirmed(4)));
        when(clock.instant()).thenReturn(DEADLINE.plusSeconds(75));
        transactions.saveBackground(second, Map.of(4, new Verification(Status.LATE)));
        assertThat(nextVerification()).isNull();
        JsonNode result = read();
        assertThat(result.get("status").asString()).isEqualTo("UPLOADED");
        assertThat(result.get("uploadDeadlineAt").asString()).isEqualTo(DEADLINE.toString());
    }

    @Test
    void staleFailureCannotReplaceClientProgressInVerifying() throws Exception {
        when(clock.instant()).thenReturn(DEADLINE);
        deadlineJob.expire();
        VerificationClaim first = transactions.claim().getFirst();
        when(verification()).thenAnswer(call -> confirmed(call.getArgument(1)));
        ok(confirm(CONFIRM));
        transactions.saveBackground(first, Map.of(4, new Verification(Status.LATE)));
        JsonNode result = read();
        assertThat(result.get("status").asString()).isEqualTo("VERIFYING");
        assertThat(result.get("confirmedPartNumbers").toString()).isEqualTo("[0]");
        assertThat(nextVerification()).isEqualTo(first.getNextVerificationAt());
        when(clock.instant()).thenReturn(nextVerification());
        verificationJob.verify();
        assertThat(read().get("status").asString()).isEqualTo("UPLOADED");
    }

    /** Проверяет единственную задачу и немедленную готовность к отправке после commit. */
    private UUID pendingJob() {
        return jdbc.queryForObject("""
            select id from video_processing_jobs where submission_id=? and state='PENDING'
               and attempt_count=0 and next_dispatch_at=created_at and created_at=updated_at
            """, UUID.class, submission);
    }

    /** Исключает создание задачи в любом состоянии до успешного подтверждения передачи. */
    private void assertNoJob() {
        assertThat(jdbc.queryForObject("select count(*) from video_processing_jobs where submission_id=?",
            Integer.class, submission)).isZero();
    }

    private Instant nextVerification() {
        Timestamp next = jdbc.queryForObject("select next_verification_at from video_submissions where id=?",
            Timestamp.class, submission);
        return next == null ? null : next.toInstant();
    }

    private JsonNode read() throws Exception {
        return ok(read(bearer, device, sign(14, submission, "")));
    }

    private HttpResponse<String> read(String authorization, UUID deviceId, String signature) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof/submissions/" + submission);
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
            .header("Authorization", authorization).header("X-Device-Id", deviceId.toString())
            .header("X-Device-Signature", signature).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private Verification verification() {
        return verifier.verify(eq(submission), anyInt(), nullable(String.class), anyLong(), any(byte[].class),
            eq(NOW.minusSeconds(1)), eq(DEADLINE));
    }

    private Verification confirmed(int number) {
        return new Verification(Status.CONFIRMED, "test", submission + "/" + number,
            "verified-" + number, NOW.minusSeconds(1), NOW);
    }

    private int storedParts() {
        return jdbc.queryForObject("select count(*) from video_parts where submission_id=?", Integer.class, submission);
    }

    private String token(UUID player) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256),
            new JWTClaimsSet.Builder().subject(player.toString()).build());
        jwt.sign(new ECDSASigner(new ECKeyGenerator(Curve.P_256).generate()));
        return "Bearer " + jwt.serialize();
    }

    private byte[] digest(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private String sign(int operation, UUID resource, String body) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update("VIDEO_PROOF_REQUEST_V1".getBytes(UTF_8));
        signer.update((byte) operation);
        signer.update(ByteBuffer.allocate(32)
            .putLong(device.getMostSignificantBits()).putLong(device.getLeastSignificantBits())
            .putLong(resource.getMostSignificantBits()).putLong(resource.getLeastSignificantBits()).array());
        signer.update(digest(body.getBytes(UTF_8)));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
    }

    private HttpResponse<String> post(String body) throws Exception {
        return send(bearer, device, sign(12, submission, body), body);
    }

    private HttpResponse<String> send(String authorization, UUID deviceId, String signature, String body) throws Exception {
        return send("upload-urls", authorization, deviceId, signature, body);
    }

    private HttpResponse<String> confirm(String body) throws Exception {
        return send("confirm-parts", bearer, device, sign(13, submission, body), body);
    }

    private HttpResponse<String> send(String operation, String authorization, UUID deviceId, String signature,
                                      String body) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof/submissions/" + submission + "/" + operation);
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json").header("Authorization", authorization)
            .header("X-Device-Id", deviceId.toString()).header("X-Device-Signature", signature)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode ok(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return json.readTree(response.body());
    }

    private void error(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(json.readTree(response.body()).at("/error/code").asString()).isEqualTo(code);
        assertThat(response.body()).doesNotContain("X-Amz-", "requiredHeaders");
    }
}
