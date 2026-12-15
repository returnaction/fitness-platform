package io.github.returnaction.fitness.videoproof.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;

import com.google.protobuf.Timestamp;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskTarget;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest;
import io.github.returnaction.fitness.videoproof.capture.dto.CaptureManifest.Part;
import io.github.returnaction.fitness.videoproof.capture.dto.FinishCaptureRequest;
import io.github.returnaction.fitness.videoproof.capture.repository.CaptureCommitmentRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.projection.CommitmentPartRow;
import io.github.returnaction.fitness.videoproof.capture.scheduler.CaptureAttemptCleanupJob;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
import io.grpc.Status;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** HTTP на Tomcat с настоящими подписями и PostgreSQL. Заменены только часы, планировщик и клиент Challenge. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@Import(CaptureAttemptIntegrationTest.DeviceLock.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"video-proof.capture.initial-prompt-timeout-seconds=12", "video-proof.capture.countdown-seconds=5"})
class CaptureAttemptIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-13T16:04:00Z");
    private static final String API = "/api/v1/video-proof/capture-attempts";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", SqlTrace.class::getName);
    }

    /** Считает команды Hibernate, не записывает параметры. */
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
    @Autowired
    private CaptureAttemptCleanupJob cleanup;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private ChallengeAccessClient challenge;

    private final UUID user = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();
    private final UUID finishKey = UUID.randomUUID();
    private final HttpClient client = HttpClient.newHttpClient();
    private KeyPair key;
    private String bearer;

    @BeforeEach
    void prepare() throws Exception {
        when(clock.instant()).thenReturn(NOW);
        allow(task, null);
        key = register(device);
        bearer = token(user);
        SqlTrace.statements.clear();
    }

    private String token(UUID player) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256),
            new JWTClaimsSet.Builder().subject(player.toString()).build());
        jwt.sign(new ECDSASigner(new ECKeyGenerator(Curve.P_256).generate()));
        return "Bearer " + jwt.serialize();
    }

    private KeyPair register(UUID deviceId) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair pair = generator.generateKeyPair();
        byte[] encoded = pair.getPublic().getEncoded();
        jdbc.update("""
            insert into trusted_capture_devices(id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
            values(?, ?, ?, ?, 'ACTIVE', 'STRICT', ?)
            """, deviceId, user, encoded, MessageDigest.getInstance("SHA-256").digest(encoded), java.sql.Timestamp.from(NOW));
        return pair;
    }

    private void allow(UUID taskId, CyclicBarrier barrier) {
        doAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            if (barrier != null) {
                barrier.await(5, TimeUnit.SECONDS);
            }
            return CheckTaskAccessResponse.newBuilder().setDecision(TaskAccessDecision.ALLOWED)
                .setChallengeId(UUID.randomUUID().toString())
                .setServerTime(Timestamp.newBuilder().setSeconds(NOW.getEpochSecond()))
                .setDeadlineAt(Timestamp.newBuilder().setSeconds(NOW.plusSeconds(60).getEpochSecond())).build();
        }).when(challenge).checkTaskAccess(user, taskId, null);
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void createsOnceAtSixtySecondsAndReplaysSnapshotAfterDeadlineWithoutRpc() throws Exception {
        JsonNode created = expect(create(task, operation), 201);
        assertSql(5);
        assertThat(created.get("captureSettings").size()).isEqualTo(16);
        assertThat(created.at("/captureSettings/maxDurationSeconds").asInt()).isEqualTo(600);
        assertThat(created.get("cameraStartDeadlineAt").asString()).isEqualTo(NOW.plusSeconds(30).toString());
        String snapshot = jdbc.queryForObject("select capture_settings::text from video_capture_attempts where user_id=?",
            String.class, user);
        assertThat(json.readTree(snapshot).size()).isEqualTo(14);
        assertThat(snapshot).doesNotContain("maxDurationSeconds", "fragmentDurationSeconds");
        when(clock.instant()).thenReturn(NOW.plusSeconds(61));
        JsonNode replay = expect(create(task, operation), 200);
        assertSql(1);
        assertThat(replay.get("captureSettings")).isEqualTo(created.get("captureSettings"));
        assertThat(replay.get("cameraStartDeadlineAt")).isEqualTo(created.get("cameraStartDeadlineAt"));
        assertThat(replay.get("attemptId")).isEqualTo(created.get("attemptId"));
        error(create(UUID.randomUUID(), operation), 409, "idempotency_conflict");
        verify(challenge).checkTaskAccess(user, task, null);
    }

    @Test
    void changedConfigurationDoesNotOverrideSavedTimeoutOrCountdown() throws Exception {
        UUID id = authorize();
        JsonNode created = expect(create(task, operation), 200);
        assertThat(created.at("/captureSettings/initialPromptTimeoutSeconds").asInt()).isEqualTo(12);
        assertThat(created.at("/captureSettings/countdownSeconds").asInt()).isEqualTo(5);
        // Имитируем запись, созданную предыдущим экземпляром с другими настройками.
        jdbc.update("""
            update video_capture_attempts set capture_settings = capture_settings ||
                '{"initialPromptTimeoutSeconds":10,"countdownSeconds":3,"cameraStartTimeoutSeconds":8}'::jsonb
            where id=?
            """, id);
        JsonNode replay = expect(create(task, operation), 200);
        assertThat(replay.at("/captureSettings/initialPromptTimeoutSeconds").asInt()).isEqualTo(10);
        assertThat(replay.at("/captureSettings/countdownSeconds").asInt()).isEqualTo(3);
        assertThat(replay.get("cameraStartDeadlineAt").asString()).isEqualTo(NOW.plusSeconds(8).toString());
        when(clock.instant()).thenReturn(NOW.plusSeconds(8));
        error(start(id), 409, "capture_start_timeout");
        verify(challenge).checkTaskAccess(user, task, null);
    }

    @Test
    void startRetryAtThirtyOneReturnsSamePromptAndCompleteDoesNotExtendActivity() throws Exception {
        UUID id = authorize();
        when(clock.instant()).thenReturn(NOW.plusSeconds(28));
        JsonNode started = expect(start(id), 200);
        assertSql(4);
        assertThat(started.at("/prompt/phase").asString()).isEqualTo("INITIAL");
        assertThat(started.at("/prompt/issuedAt")).isEqualTo(started.get("startedAt"));
        when(clock.instant()).thenReturn(NOW.plusSeconds(31));
        JsonNode repeated = expect(start(id), 200);
        assertSql(3);
        assertThat(repeated.get("prompt")).isEqualTo(started.get("prompt"));
        assertThat(repeated.get("startedAt")).isEqualTo(started.get("startedAt"));
        UUID prompt = UUID.fromString(started.at("/prompt/promptId").asString());
        JsonNode first = expect(complete(id, prompt), 200);
        assertSql(4);
        when(clock.instant()).thenReturn(NOW.plusSeconds(32));
        assertThat(expect(complete(id, prompt), 200).get("completedAt")).isEqualTo(first.get("completedAt"));
        assertSql(3);
        assertThat(jdbc.queryForObject("select started_at=last_activity_at and version=2 from video_capture_attempts where id=?",
            Boolean.class, id)).isTrue();
        JsonNode status = expect(status(id), 200);
        assertSql(1);
        assertThat(status.get("lastAcceptedPartNumber").isNull()).isTrue();
        assertThat(status.get("state").asString()).isEqualTo("CAPTURING");
        assertThat(status.has("authorizationRecoveryBlocked")).isFalse();
        assertThat(status.has("deviceId")).isFalse();
        JsonNode failed = expect(abort(id, "INITIAL_PROMPT_TIMEOUT"), 200);
        assertThat(failed.get("failureCode").asString()).isEqualTo("INITIAL_PROMPT_TIMEOUT");
        assertThat(failed.get("sealedAt").isNull()).isTrue();
        assertThat(expect(abort(id, "USER_CANCELLED"), 200).get("failureCode")).isEqualTo(failed.get("failureCode"));
        assertThat(expect(complete(id, prompt), 200).get("completedAt")).isEqualTo(first.get("completedAt"));
        error(start(id), 409, "capture_attempt_failed");
        verify(challenge).checkTaskAccess(user, task, null);
    }

    @Test
    void checksTimeAfterWaitingForDeviceLock(@Autowired DeviceLock lock) throws Exception {
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> creation = lock.holdUntil(device, NOW.plusNanos(1),
                () -> create(task, operation), worker);
            error(creation.get(), 409, "insufficient_time_to_start");
            when(clock.instant()).thenReturn(NOW);
            UUID id = authorize();
            Future<HttpResponse<String>> start = lock.holdUntil(device, NOW.plusSeconds(30), () -> start(id), worker);
            error(start.get(), 409, "capture_start_timeout");
        }
    }

    @Test
    void schedulesAttemptCleanup(@Autowired ScheduledTaskHolder tasks) {
        String method = CaptureAttemptCleanupJob.class.getName() + ".expireAttempts";
        assertThat(tasks.getScheduledTasks()).filteredOn(task -> method.equals(task.toString()))
            .singleElement().satisfies(scheduled -> {
                FixedDelayTask task = (FixedDelayTask) scheduled.getTask();
                assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofSeconds(15));
            });
    }

    /** Переводим часы только после того, как второе соединение действительно ждёт строку устройства. */
    @TestComponent
    @RequiredArgsConstructor
    static class DeviceLock {
        private final JdbcTemplate jdbc;
        private final Clock clock;

        @Transactional
        public List<Future<HttpResponse<String>>> holdInserts(ExecutorService workers,
                Callable<HttpResponse<String>> first, Callable<HttpResponse<String>> second) {
            // Обе транзакции успеют пройти предварительные проверки до конфликта уникальности.
            jdbc.execute("lock table video_capture_attempts in share mode");
            return waitForBoth(workers, first, second);
        }

        @Transactional
        public List<Future<HttpResponse<String>>> holdAttempt(UUID id, ExecutorService workers,
                Callable<HttpResponse<String>> command) {
            jdbc.queryForObject("select id from video_capture_attempts where id=? for update", UUID.class, id);
            return waitForBoth(workers, command, command);
        }

        private List<Future<HttpResponse<String>>> waitForBoth(ExecutorService workers,
                Callable<HttpResponse<String>> first, Callable<HttpResponse<String>> second) {
            var requests = List.of(workers.submit(first), workers.submit(second));
            // Вторая сессия может ждать первую в очереди за строкой.
            await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() -> jdbc.queryForObject("""
                with blocked as (
                    select distinct pid from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid))
                )
                select count(distinct pid) = 2 from pg_locks
                 where not granted and (pid in (select pid from blocked)
                    or exists (select from blocked b where b.pid = any(pg_blocking_pids(pg_locks.pid))))
                """, Boolean.class));
            return requests;
        }

        @Transactional
        public Future<HttpResponse<String>> holdUntil(UUID device, Instant deadline,
                                                      Callable<HttpResponse<String>> command, ExecutorService worker) {
            jdbc.queryForObject("select id from trusted_capture_devices where id=? for update", UUID.class, device);
            Future<HttpResponse<String>> result = worker.submit(command);
            await().pollInSameThread().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject("""
                select exists(select from pg_locks where locktype='transactionid' and not granted
                              and pg_backend_pid() = any(pg_blocking_pids(pid)))
                """, Boolean.class));
            when(clock.instant()).thenReturn(deadline);
            return result;
        }
    }

    @Test
    void checksAccessAgainAfterPreviewAndDoesNotWriteOnDenialOrOutage() throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof/tasks/" + task + "/preparation");
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12))
            .header("Authorization", bearer).GET().build();
        HttpResponse<String> preparation = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(preparation.statusCode()).isEqualTo(200);
        assertThat(json.readTree(preparation.body()).get("nextAction").asString()).isEqualTo("PREVIEW");
        doReturn(CheckTaskAccessResponse.newBuilder().setDecision(TaskAccessDecision.UNAVAILABLE)
            .setServerTime(Timestamp.newBuilder().setSeconds(NOW.getEpochSecond())).build())
            .when(challenge).checkTaskAccess(user, task, null);
        error(create(task, operation), 409, "task_unavailable");
        doThrow(new ChallengeUnavailableException(new IllegalStateException()))
            .when(challenge).checkTaskAccess(user, task, null);
        error(create(task, operation), 503, "service_unavailable");
        verify(challenge, times(3)).checkTaskAccess(user, task, null);
        assertThat(SqlTrace.statements).noneMatch(sql -> sql.contains("insert into"));
        assertThat(jdbc.queryForObject("select count(*) from video_capture_attempts where user_id=?", Integer.class, user))
            .isZero();
    }

    @Test
    void sealedFailureBlocksAnotherAttemptAndRemainsUnchanged() throws Exception {
        UUID id = authorize();
        expect(start(id), 200);
        jdbc.update("""
            update video_capture_attempts
               set state='FAILED', failure_code='TASK_UNAVAILABLE', sealed_at=started_at, finished_at=started_at,
                   signed_manifest='manifest', finish_operation_id=gen_random_uuid(),
                   pending_submission_id=gen_random_uuid(), begin_operation_id=gen_random_uuid()
             where id=?
            """, id);
        String query = "select to_jsonb(a)::text from video_capture_attempts a where user_id=?";
        String before = jdbc.queryForObject(query, String.class, user);
        error(create(task, UUID.randomUUID()), 409, "submission_already_exists");
        assertThat(jdbc.queryForObject(query, String.class, user)).isEqualTo(before);
    }

    @Test
    void rejectsLateCreationWithoutInsertingAnything() throws Exception {
        when(clock.instant()).thenReturn(NOW.plusNanos(1));
        error(create(task, operation), 409, "insufficient_time_to_start");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        error(create(task, operation), 409, "task_deadline_passed");
        assertThat(jdbc.queryForObject("select count(*) from video_capture_attempts where user_id=?", Integer.class, user))
            .isZero();
    }

    @Test
    void firstStartAtThirtyOneFailsAndClosesAttemptWithoutPrompt() throws Exception {
        UUID id = authorize();
        when(clock.instant()).thenReturn(NOW.plusSeconds(31));
        error(start(id), 409, "capture_start_timeout");
        assertThat(expect(status(id), 200).get("failureCode").asString()).isEqualTo("CAMERA_START_FAILED");
        assertThat(jdbc.queryForObject("select count(*) from capture_prompts where attempt_id=?", Integer.class, id)).isZero();
    }

    @Test
    void schedulerUsesOriginalTimeout() throws Exception {
        UUID id = authorize();
        when(clock.instant()).thenReturn(NOW.plusSeconds(29));
        cleanup.expireAttempts();
        assertThat(expect(status(id), 200).get("state").asString()).isEqualTo("AUTHORIZED");
        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        cleanup.expireAttempts();
        assertThat(expect(status(id), 200).get("failureCode").asString()).isEqualTo("CAMERA_START_FAILED");
    }

    @Test
    void rolledBackPromptInsertLeavesAttemptAuthorized() throws Exception {
        UUID id = authorize();
        jdbc.execute("alter table capture_prompts add constraint simulate_failure check (false) not valid");
        try {
            error(start(id), 503, "service_unavailable");
        } finally {
            jdbc.execute("alter table capture_prompts drop constraint simulate_failure");
        }
        assertThat(expect(status(id), 200).get("state").asString()).isEqualTo("AUTHORIZED");
        expect(start(id), 200);
    }

    @Test
    void replayOnlyNeverCreatesAnAttemptAfterCancellation() throws Exception {
        Map<String, Object> lookup = Map.of("taskId", task, "deviceId", device, "replayOnly", true);
        error(post(request("").header("Idempotency-Key", operation.toString()), lookup), 404, "capture_attempt_not_found");
        verifyNoInteractions(challenge);
        assertSql(1);

        UUID id = authorize();
        when(clock.instant()).thenReturn(NOW.plusSeconds(7));
        JsonNode replay = expect(post(request("").header("Idempotency-Key", operation.toString()), lookup), 200);
        assertSql(1);
        assertThat(replay.get("attemptId").asString()).isEqualTo(id.toString());
        assertThat(replay.get("cameraStartDeadlineAt").asString()).isEqualTo(NOW.plusSeconds(30).toString());
        verify(challenge).checkTaskAccess(user, task, null);
        expect(abort(id, "USER_CANCELLED"), 200);
    }

    @Test
    void rejectsNumericAbortReasonEvenWithValidCancellationSignature() throws Exception {
        UUID id = authorize();
        String signature = sign("VIDEO_PROOF_ABORT_V1", id, null, "USER_CANCELLED");
        error(post(request("/" + id + "/abort"), Map.of("reason", 0, "signature", signature)),
            400, "invalid_request");
        assertThat(expect(status(id), 200).get("state").asString()).isEqualTo("AUTHORIZED");
        assertThat(expect(abort(id, "USER_CANCELLED"), 200).get("state").asString()).isEqualTo("ABORTED");
    }

    @Test
    void earlyDeadlineReportLeavesCaptureOpenForReconciliation() throws Exception {
        UUID id = authorize();
        when(clock.instant()).thenReturn(NOW.plusSeconds(29));
        expect(start(id), 200);
        when(clock.instant()).thenReturn(NOW.plusSeconds(58));
        error(abort(id, "TASK_DEADLINE_PASSED"), 409, "invalid_capture_state");
        assertThat(expect(status(id), 200).get("state").asString()).isEqualTo("CAPTURING");
        JsonNode failed = expect(abort(id, "CAMERA_INTERRUPTED"), 200);
        assertThat(failed.get("failureCode").asString()).isEqualTo("CAMERA_INTERRUPTED");
    }

    @Test
    void deadlineBeatsCancellationAndRevocationAllowsOnlyRead() throws Exception {
        UUID id = authorize();
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        JsonNode failed = expect(abort(id, "USER_CANCELLED"), 200);
        assertThat(failed.get("failureCode").asString()).isEqualTo("TASK_DEADLINE_PASSED");
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=now() where id=?", device);
        error(abort(id, "USER_CANCELLED"), 409, "device_revoked");
        error(create(task, operation), 409, "device_revoked");
        assertThat(expect(status(id), 200).get("failureCode")).isEqualTo(failed.get("failureCode"));
    }

    @Test
    void rejectsExpiredPromptAndCleansUpStaleActivity() throws Exception {
        UUID id = authorize();
        UUID prompt = UUID.fromString(expect(start(id), 200).at("/prompt/promptId").asString());
        error(complete(id, UUID.randomUUID()), 404, "capture_prompt_not_found");
        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        error(complete(id, prompt), 409, "capture_timeout");
        cleanup.expireAttempts();
        assertThat(expect(status(id), 200).get("failureCode").asString()).isEqualTo("ACTIVITY_TIMEOUT");
    }

    @Test
    void rejectsRevokedOrLocalRegistrationsBeforeCallingChallenge() throws Exception {
        jdbc.update("update trusted_capture_devices set attestation_mode='LOCAL' where id=?", device);
        error(create(task, operation), 409, "device_registration_required");
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=now() where id=?", device);
        error(create(task, operation), 409, "device_revoked");
        verifyNoInteractions(challenge);
    }

    @Test
    void simultaneousRetriesAndCancellationAllowAnotherAttemptWithANewKey() throws Exception {
        allow(task, new CyclicBarrier(2));
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<HttpResponse<String>> first = workers.submit(() -> create(task, operation));
            Future<HttpResponse<String>> second = workers.submit(() -> create(task, operation));
            HttpResponse<String> a = first.get();
            HttpResponse<String> b = second.get();
            assertThat(List.of(a.statusCode(), b.statusCode())).containsExactlyInAnyOrder(201, 200);
            JsonNode created = expect(a.statusCode() == 201 ? a : b, 201);
            assertThat(expect(a.statusCode() == 200 ? a : b, 200)).isEqualTo(created);
            UUID id = UUID.fromString(created.get("attemptId").asString());
            JsonNode cancelled = expect(abort(id, "USER_CANCELLED"), 200);
            assertThat(cancelled.get("state").asString()).isEqualTo("ABORTED");
            assertThat(cancelled.has("sealedAt")).isFalse();
            error(start(id), 409, "capture_attempt_aborted");
            assertThat(expect(create(task, operation), 200).get("state").asString()).isEqualTo("ABORTED");
            allow(task, null);
            expect(create(task, UUID.randomUUID()), 201);
        }
    }

    @Test
    void competingTasksWithOneKeyCannotBypassUniqueness(@Autowired DeviceLock lock) throws Exception {
        UUID another = UUID.randomUUID();
        UUID otherDevice = UUID.randomUUID();
        register(otherDevice);
        CyclicBarrier barrier = new CyclicBarrier(2);
        allow(task, barrier);
        allow(another, barrier);
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            var requests = lock.holdInserts(workers, () -> create(task, operation),
                () -> create(another, operation, otherDevice));
            HttpResponse<String> a = requests.getFirst().get();
            HttpResponse<String> b = requests.getLast().get();
            assertThat(List.of(a.statusCode(), b.statusCode())).containsExactlyInAnyOrder(201, 409);
            error(a.statusCode() == 409 ? a : b, 409, "idempotency_conflict");
            assertThat(SqlTrace.statements).filteredOn(sql -> sql.contains("insert into video_capture_attempts")).hasSize(2);
            UUID winner = UUID.fromString(expect(a.statusCode() == 201 ? a : b, 201).get("attemptId").asString());
            assertThat(jdbc.queryForList("select id from video_capture_attempts where user_id=?", UUID.class, user))
                .containsExactly(winner);
        }
    }

    @Test
    void competingKeysCreateOneAttemptAndConcurrentStartsShareOnePrompt(@Autowired DeviceLock lock) throws Exception {
        allow(task, new CyclicBarrier(2));
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<HttpResponse<String>> first = workers.submit(() -> create(task, operation));
            Future<HttpResponse<String>> second = workers.submit(() -> create(task, UUID.randomUUID()));
            HttpResponse<String> a = first.get();
            HttpResponse<String> b = second.get();
            assertThat(List.of(a.statusCode(), b.statusCode())).containsExactlyInAnyOrder(201, 409);
            error(a.statusCode() == 409 ? a : b, 409, "capture_already_active");
            UUID id = UUID.fromString(expect(a.statusCode() == 201 ? a : b, 201).get("attemptId").asString());
            var starts = lock.holdAttempt(id, workers, () -> start(id));
            JsonNode initial = expect(starts.getFirst().get(), 200).get("prompt");
            assertThat(expect(starts.getLast().get(), 200).get("prompt")).isEqualTo(initial);
            UUID prompt = UUID.fromString(initial.get("promptId").asString());
            var completions = lock.holdAttempt(id, workers, () -> complete(id, prompt));
            assertThat(expect(completions.getFirst().get(), 200)).isEqualTo(expect(completions.getLast().get(), 200));
        }
    }

    @Test
    void acceptsTwentyThreeSecondsAndKeepsFirstReceiptAfterClosure() throws Exception {
        UUID id = authorize();
        expect(start(id), 200);
        SignedPart init = part(id, -1, 1_000_000, 0, null);
        SqlTrace.statements.clear();
        JsonNode accepted = expect(commit(id, init), 200);
        assertSql(5);
        assertThat(accepted.get("attemptId").asString()).isEqualTo(id.toString());
        assertThat(accepted.get("partNumber").asInt()).isEqualTo(-1);
        assertThat(accepted.get("receivedAt").asString()).isEqualTo(NOW.toString());
        SignedPart previous = init;
        int elapsed = 0;
        for (int number = 0; number < 3; number++) {
            int seconds = number == 2 ? 3 : 10;
            elapsed += seconds;
            when(clock.instant()).thenReturn(NOW.plusSeconds(elapsed));
            previous = part(id, number, 10_000_000, seconds * 1000, previous.hash());
            expect(commit(id, previous), 200);
            assertSql(5);
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(28));
        JsonNode replay = expect(commit(id, init), 200);
        assertSql(3);
        assertThat(replay.get("receivedAt")).isEqualTo(accepted.get("receivedAt"));
        assertThat(replay.get("serverTime").asString()).isEqualTo(NOW.plusSeconds(28).toString());
        assertThat(jdbc.queryForObject("""
            select version=6 and updated_at=last_activity_at and last_activity_at=?
              from video_capture_attempts where id=?
            """, Boolean.class, java.sql.Timestamp.from(NOW.plusSeconds(23)), id)).isTrue();
        assertThat(jdbc.queryForList("""
            select duration_ms from capture_commitments where attempt_id=? order by part_number
            """, Integer.class, id)).containsExactly(0, 10000, 10000, 3000);
        assertThat(expect(status(id), 200).get("lastAcceptedPartNumber").asInt()).isEqualTo(2);
        verify(challenge, times(1)).checkTaskAccess(user, task, null);

        error(commit(id, part(id, -1, 2, 0, null)), 409, "commitment_conflict");
        Base64.Decoder decoder = Base64.getUrlDecoder();
        ObjectNode last = previous.body();
        error(commit(id, part(id, 2, 100, 3000, decoder.decode(last.get("previousCommitmentHash").asString()))),
            409, "commitment_conflict");
        assertThat(jdbc.queryForObject("""
            select size_bytes=? and sha256=? and previous_commitment_hash=? and commitment_hash=? and signature=?
              from capture_commitments where attempt_id=? and part_number=2
            """, Boolean.class, last.get("sizeBytes").asLong(), decoder.decode(last.get("sha256").asString()),
            decoder.decode(last.get("previousCommitmentHash").asString()), previous.hash(),
            decoder.decode(last.get("signature").asString()), id)).isTrue();
        JsonNode failed = expect(abort(id, "COMMITMENT_CONFLICT"), 200);
        assertThat(failed.get("failureCode").asString()).isEqualTo("COMMITMENT_CONFLICT");
        assertThat(expect(commit(id, init), 200)).isEqualTo(replay);
        error(commit(id, part(id, -1, 2, 0, null)), 409, "commitment_conflict");
        error(commit(id, part(id, 3, 10, 1000, previous.hash())), 409, "invalid_capture_state");
    }

    @Test
    void checksOwnerSignatureOrderChainAndSnapshotWithoutAdvancingOnFailure() throws Exception {
        UUID id = authorize();
        SignedPart init = part(id, -1, 100, 0, null);
        error(commit(id, init), 409, "invalid_capture_state");
        expect(start(id), 200);
        String owner = bearer;
        bearer = token(UUID.randomUUID());
        error(commit(id, init), 404, "capture_attempt_not_found");
        bearer = owner;
        error(commit(id, part(UUID.randomUUID(), -1, 100, 0, null)), 422, "invalid_device_signature");
        error(commit(id, part(id, -1, 1_000_001, 0, null)), 400, "invalid_request");

        SignedPart first = part(id, 0, 200, 10000, init.hash());
        JsonNode missing = expect(commit(id, first), 409);
        assertThat(missing.at("/error/code").asString()).isEqualTo("unexpected_part_number");
        assertThat(missing.get("expectedPartNumber").asInt()).isEqualTo(-1);
        expect(commit(id, init), 200);
        assertThat(expect(commit(id, part(id, 1, 200, 10000, first.hash())), 409)
            .get("expectedPartNumber").asInt()).isZero();
        error(commit(id, part(id, 0, 200, 10000, new byte[32])), 409, "invalid_commitment_chain");
        jdbc.update("""
            update video_capture_attempts set max_duration_seconds=11,
                capture_settings=capture_settings || '{"maxMediaPartSizeBytes":200}' where id=?
            """, id);
        error(commit(id, part(id, 0, 201, 10000, init.hash())), 400, "invalid_request");
        expect(commit(id, first), 200);
        error(commit(id, part(id, 1, 100, Integer.MAX_VALUE, first.hash())), 400, "invalid_request");
        error(commit(id, part(id, 1, 100, 1001, first.hash())), 400, "invalid_request");
        expect(commit(id, part(id, 1, 100, 1000, first.hash())), 200);
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=now() where id=?", device);
        error(commit(id, init), 409, "device_revoked");
    }

    @Test
    void refusesInvalidCommitmentTypesAndMissingExplicitNullBeforeWriting() throws Exception {
        UUID id = authorize();
        expect(start(id), 200);
        ObjectNode body = part(id, -1, 100, 0, null).body();
        String path = "/" + id + "/commitments";
        SqlTrace.statements.clear();
        error(post(request(path), body.deepCopy().put("sizeBytes", 100.2)), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("durationMs", "0")), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("partNumber", -1.2)), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("sha256", "AA")), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("signature", 12)), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("unexpected", true)), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("durationMs", 1)), 400, "invalid_request");
        error(post(request(path), body.deepCopy().put("partNumber", 0).put("durationMs", 1)), 400, "invalid_request");
        body.remove("previousCommitmentHash");
        error(post(request(path), body), 400, "invalid_request");
        assertSql(0);
    }

    @Test
    void rollsBackInsertOnActivityFailureThenSerializesTwoRetries(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        expect(start(id), 200);
        SignedPart init = part(id, -1, 100, 0, null);
        jdbc.execute("alter table video_capture_attempts add constraint fail_activity check (false) not valid");
        try {
            error(commit(id, init), 503, "service_unavailable");
        } finally {
            jdbc.execute("alter table video_capture_attempts drop constraint fail_activity");
        }
        assertThat(jdbc.queryForObject("select count(*) from capture_commitments where attempt_id=?", Long.class, id))
            .isZero();
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            List<Future<HttpResponse<String>>> responses = lock.holdAttempt(id, workers, () -> commit(id, init));
            assertThat(expect(responses.getFirst().get(), 200)).isEqualTo(expect(responses.getLast().get(), 200));
        }
        assertThat(jdbc.queryForObject("select version from video_capture_attempts where id=?", Long.class, id))
            .isEqualTo(3L);
    }

    @Test
    void checksTimeoutAfterDeviceLockAndRejectsAtTaskDeadline(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        expect(start(id), 200);
        SignedPart init = part(id, -1, 100, 0, null);
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = lock.holdUntil(device, NOW.plusSeconds(30), () -> commit(id, init), worker);
            error(delayed.get(), 409, "capture_timeout");
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        error(commit(id, init), 409, "task_deadline_passed");
    }

    @Test
    void requiresOriginalDeviceAndCompletedInitialBeforeConsideringFreshMedia() throws Exception {
        UUID id = authorize();
        error(finalPrompt(id), 409, "invalid_capture_state");
        JsonNode start = expect(start(id), 200);
        String path = "/" + id + "/final-prompt";
        error(post(request(path), Map.of("signature", "")), 400, "invalid_request");
        error(post(request(path), Map.of("signature", sign("VIDEO_PROOF_CAPTURE_START_V1", id, null, null))),
            422, "invalid_device_signature");
        error(post(request(path).setHeader("Authorization", token(UUID.randomUUID())),
            Map.of("signature", sign("VIDEO_PROOF_FINAL_PROMPT_V1", id, null, null))), 404, "capture_attempt_not_found");
        error(finalPrompt(id), 409, "initial_prompt_not_completed");
        expect(complete(id, UUID.fromString(start.at("/prompt/promptId").asString())), 200);
        error(finalPrompt(id), 409, "fresh_commitment_required");
        expect(commit(id, part(id, -1, 100, 0, null)), 200);
        error(finalPrompt(id), 409, "fresh_commitment_required");
        assertThat(jdbc.queryForObject("select count(*) from capture_prompts where attempt_id=?", Integer.class, id))
            .isOne();
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=now() where id=?", device);
        error(finalPrompt(id), 409, "device_revoked");
    }

    @Test
    void firstIssueAtExactAgeThenSameFinalAfterLostResponseAndClosure() throws Exception {
        UUID id = authorize();
        JsonNode initial = expect(start(id), 200).get("prompt");
        expect(complete(id, UUID.fromString(initial.get("promptId").asString())), 200);
        firstMedia(id);
        when(clock.instant()).thenReturn(NOW.plusSeconds(20));
        SqlTrace.statements.clear();
        JsonNode issued = expect(finalPrompt(id), 200);
        assertSql(5);
        assertThat(issued.get("attemptId").asString()).isEqualTo(id.toString());
        assertThat(issued.get("state").asString()).isEqualTo("CAPTURING");
        assertThat(issued.at("/prompt/phase").asString()).isEqualTo("FINAL");
        assertThat(issued.at("/prompt/action")).isNotEqualTo(initial.get("action"));
        assertThat(issued.at("/prompt/issuedAt").asString()).isEqualTo(NOW.plusSeconds(20).toString());
        assertThat(jdbc.queryForObject("""
            select a.last_activity_at=? and a.version=4 and p.completed_at is null
              from video_capture_attempts a join capture_prompts p on p.attempt_id=a.id
             where a.id=? and p.phase='FINAL'
            """, Boolean.class, java.sql.Timestamp.from(NOW.plusSeconds(10)), id)).isTrue();
        when(clock.instant()).thenReturn(NOW.plusSeconds(21));
        assertThat(expect(finalPrompt(id), 200).get("prompt")).isEqualTo(issued.get("prompt"));
        assertThat(SqlTrace.statements).noneMatch(sql -> sql.contains("capture_commitments"));
        assertSql(3);
        error(complete(id, UUID.fromString(issued.at("/prompt/promptId").asString())), 409, "invalid_prompt_phase");
        expect(abort(id, "USER_CANCELLED"), 200);
        when(clock.instant()).thenReturn(NOW.plusSeconds(61));
        JsonNode replay = expect(finalPrompt(id), 200);
        assertThat(replay.get("state").asString()).isEqualTo("ABORTED");
        assertThat(replay.get("prompt")).isEqualTo(issued.get("prompt"));
        verify(challenge).checkTaskAccess(user, task, null);
    }

    @Test
    void rejectedAtTenSecondsAndOneMillisecondUntilNewMediaArrives(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        completeFirstAction(id);
        SignedPart media = firstMedia(id);
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = lock.holdUntil(device, NOW.plusMillis(20001),
                () -> finalPrompt(id), worker);
            error(delayed.get(), 409, "fresh_commitment_required");
        }
        expect(commit(id, media), 200);
        error(finalPrompt(id), 409, "fresh_commitment_required");
        expect(commit(id, part(id, 1, 200, 10000, media.hash())), 200);
        expect(finalPrompt(id), 200);
    }

    @Test
    void honorsSavedFreshnessAndTimeoutWhileWaiting() throws Exception {
        UUID id = authorize();
        jdbc.update("""
            update video_capture_attempts set capture_settings=capture_settings || '{"maxCommitmentAgeSeconds":3}'
             where id=?
            """, id);
        completeFirstAction(id);
        firstMedia(id);
        when(clock.instant()).thenReturn(NOW.plusSeconds(13).plusNanos(1));
        error(finalPrompt(id), 409, "fresh_commitment_required");
        when(clock.instant()).thenReturn(NOW.plusSeconds(40));
        error(finalPrompt(id), 409, "capture_timeout");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        error(finalPrompt(id), 409, "task_deadline_passed");
        assertThat(jdbc.queryForObject("select count(*) from capture_prompts where attempt_id=?", Integer.class, id))
            .isOne();
    }

    @Test
    void concurrentRequestsShareOneFinal(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        completeFirstAction(id);
        firstMedia(id);
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            List<Future<HttpResponse<String>>> requests = lock.holdAttempt(id, workers, () -> finalPrompt(id));
            JsonNode first = expect(requests.getFirst().get(), 200);
            assertThat(expect(requests.getLast().get(), 200)).isEqualTo(first);
        }
        assertThat(jdbc.queryForObject("select count(*) from capture_prompts where attempt_id=? and phase='FINAL'",
            Integer.class, id)).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"APP_BACKGROUNDED", "SCREEN_LOCKED", "DEVICE_OVERHEATED", "MICROPHONE_INTERRUPTED"})
    void lostAbortResponseKeepsReasonAndTimeBeforeSeal(String reason) throws Exception {
        UUID id = authorize();
        completeFirstAction(id);
        firstMedia(id);
        expect(finalPrompt(id), 200);
        expect(abort(id, reason), 200);
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        JsonNode restored = expect(status(id), 200);
        assertThat(restored.get("state").asString()).isEqualTo("FAILED");
        assertThat(restored.get("failureCode").asString()).isEqualTo(reason);
        assertThat(restored.get("sealedAt").isNull()).isTrue();
        JsonNode retry = expect(abort(id, "USER_CANCELLED"), 200);
        assertThat(retry.get("finishedAt")).isEqualTo(restored.get("finishedAt"));
        assertThat(retry.get("failureCode").asString()).isEqualTo(reason);
    }

    @Test
    void taskDeadlineWinsWhenCancellationWaitsForDevice(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        completeFirstAction(id);
        firstMedia(id);
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = lock.holdUntil(device, NOW.plusSeconds(60),
                () -> abort(id, "USER_CANCELLED"), worker);
            JsonNode interrupted = expect(delayed.get(), 200);
            assertThat(interrupted.get("failureCode").asString()).isEqualTo("TASK_DEADLINE_PASSED");
        }
        error(finalPrompt(id), 409, "invalid_capture_state");
    }

    @Test
    void cannotIssueFirstFinalAtCaptureLimit() throws Exception {
        UUID id = authorize();
        jdbc.update("update video_capture_attempts set max_duration_seconds=20 where id=?", id);
        completeFirstAction(id);
        SignedPart media = firstMedia(id);
        when(clock.instant()).thenReturn(NOW.plusSeconds(20));
        error(finalPrompt(id), 409, "capture_timeout");
        error(commit(id, part(id, 1, 200, 10000, media.hash())), 409, "capture_timeout");
        cleanup.expireAttempts();
        assertThat(expect(status(id), 200).get("failureCode").asString()).isEqualTo("CAPTURE_TIMEOUT");
    }

    @Test
    void finalFiveSecondsBeforeLimitAllowsRemainingPartsUntilGraceExpires(
        @Autowired CaptureCommitmentRepository captureCommitmentRepo) throws Exception {
        UUID id = authorize();
        jdbc.update("""
            update video_capture_attempts set max_duration_seconds=20,
                capture_settings=capture_settings || '{"finishGracePeriodSeconds":5}' where id=?
            """, id);
        completeFirstAction(id);
        SignedPart media = firstMedia(id);
        when(clock.instant()).thenReturn(NOW.plusSeconds(15));
        expect(finalPrompt(id), 200);
        when(clock.instant()).thenReturn(NOW.plusSeconds(24));
        cleanup.expireAttempts();
        SignedPart tail = part(id, 1, 250, 9500, media.hash());
        expect(commit(id, tail), 200);
        SqlTrace.statements.clear();
        List<CommitmentPartRow> parts = captureCommitmentRepo.findParts(id);
        assertSql(1);
        assertThat(parts).extracting(CommitmentPartRow::getPartNumber).containsExactly(-1, 0, 1);
        assertThat(parts).extracting(CommitmentPartRow::getDurationMs).containsExactly(0, 10000, 9500);
        assertThat(parts).extracting(CommitmentPartRow::getSizeBytes).containsExactly(100L, 200L, 250L);
        assertThat(parts.getLast().getCommitmentHash()).isEqualTo(tail.hash());
        when(clock.instant()).thenReturn(NOW.plusSeconds(25));
        error(commit(id, part(id, 2, 100, 500, tail.hash())), 409, "capture_timeout");
        cleanup.expireAttempts();
        assertThat(expect(status(id), 200).get("failureCode").asString()).isEqualTo("CAPTURE_TIMEOUT");
    }

    /** Два размера набора требуют одинакового числа запросов и одного чтения всех описаний. */
    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void sealsBeforeRpcAndReplaysSubmissionAfterDeadline(int mediaCount) throws Exception {
        UUID id = authorize();
        CaptureManifest manifest = readyToFinish(id, mediaCount);
        FinishCaptureRequest body = signedFinish(manifest);
        doAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            assertThat(SqlTrace.statements).filteredOn(sql -> sql.contains("from capture_commitments")).hasSize(1);
            assertSql(6);
            BeginProofUploadRequest command = call.getArgument(0);
            assertThat(command.getUserId()).isEqualTo(user.toString());
            assertThat(command.getTaskId()).isEqualTo(task.toString());
            assertThat(command.getOperationId()).isNotEqualTo(finishKey.toString());
            UUID challengeId = jdbc.queryForObject("""
                select a.challenge_id from video_capture_attempts a join capture_prompts p on p.attempt_id=a.id
                 where a.id=? and a.user_id=? and a.state='SEALED' and a.finish_operation_id=?
                   and a.begin_operation_id=? and a.pending_submission_id=? and a.signed_manifest=?
                   and p.phase='FINAL' and p.completed_at=a.sealed_at
                   and a.next_authorization_retry_at=a.sealed_at + interval '15 seconds'
                """, UUID.class, id, user, finishKey, UUID.fromString(command.getOperationId()),
                UUID.fromString(command.getSubmissionId()), json.writeValueAsBytes(body));
            assertThat(challengeId).isNotNull();
            return permission(command, challengeId);
        }).when(challenge).beginProofUpload(any(), any());
        SqlTrace.statements.clear();
        JsonNode result = expect(finish(body, finishKey), 200);
        assertSql(3);
        assertThat(result.size()).isEqualTo(10);
        assertThat(result.get("state").asString()).isEqualTo("UPLOAD_STARTED");
        assertThat(result.get("submissionStatus").asString()).isEqualTo("UPLOADING");
        assertThat(result.get("totalParts").asInt()).isEqualTo(mediaCount + 1);
        assertThat(result.get("totalBytes").asLong()).isEqualTo(100L + 200L * mediaCount);
        assertThat(result.get("maxPartsPerRequest").asInt()).isEqualTo(5);
        assertThat(result.get("uploadDeadlineAt").asString()).isEqualTo(NOW.plusSeconds(3660).toString());
        when(clock.instant()).thenReturn(NOW.plusSeconds(61));
        JsonNode replay = expect(finish(signedFinish(manifest), finishKey), 200);
        assertThat(replay.get("submissionId")).isEqualTo(result.get("submissionId"));
        assertThat(replay.get("uploadStartedAt")).isEqualTo(result.get("uploadStartedAt"));
        error(finish(body, UUID.randomUUID()), 409, "idempotency_conflict");
        error(finish(signedFinish(withPrompt(manifest, UUID.randomUUID())), finishKey), 409, "idempotency_conflict");
        error(abort(id, "USER_CANCELLED"), 409, "invalid_capture_state");
        verify(challenge).beginProofUpload(any(), any());
    }

    /** Конфликт записи попытки должен откатить подтверждение FINAL и оба ID. */
    @Test
    void rollsBackFinalAndSuppressesRpcOnFailedSeal() throws Exception {
        UUID id = authorize();
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 1));
        jdbc.execute("alter table video_capture_attempts add constraint fail_seal check (state <> 'SEALED') not valid");
        try {
            error(finish(request, finishKey), 503, "service_unavailable");
        } finally {
            jdbc.execute("alter table video_capture_attempts drop constraint fail_seal");
        }
        assertOpenFinal(id);
        verify(challenge, never()).beginProofUpload(any(), any());
    }

    /** Параллельные команды не дублируют RPC. После потери ответа PUT по-прежнему недоступен. */
    @Test
    void twoFinishesWithUnknownOutcomeKeepOnePendingCommand(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 1));
        doThrow(Status.DEADLINE_EXCEEDED.asRuntimeException()).when(challenge).beginProofUpload(any(), any());
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            List<Future<HttpResponse<String>>> requests = lock.holdAttempt(id, workers, () -> finish(request, finishKey));
            JsonNode pending = expect(requests.getFirst().get(), 202);
            assertThat(expect(requests.getLast().get(), 202)).isEqualTo(pending);
            assertThat(pending.size()).isEqualTo(3);
            assertThat(pending.get("state").asString()).isEqualTo("SEALED");
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(61));
        expect(finish(request, finishKey), 202);
        JsonNode restored = expect(status(id), 200);
        assertThat(restored.get("authorizationRecoveryBlocked").asBoolean()).isFalse();
        assertThat(restored.has("submissionId")).isFalse();
        verify(challenge).beginProofUpload(any(), any());
    }

    @Test
    void expiredGatewayBudgetKeepsSealedForRecovery() throws Exception {
        UUID id = authorize();
        FinishCaptureRequest body = signedFinish(readyToFinish(id, 1));
        long deadline = NOW.toEpochMilli();
        doAnswer(call -> {
            assertThat((Long) call.getArgument(1)).isEqualTo(deadline);
            assertThat(isActualTransactionActive()).isFalse();
            throw new ChallengeUnavailableException();
        }).when(challenge).beginProofUpload(any(), any());
        HttpRequest.Builder request = request("/" + id + "/finish")
            .header("Idempotency-Key", finishKey.toString())
            .header("X-Request-Deadline-Millis", Long.toString(deadline));
        assertThat(expect(post(request, body), 202).get("state").asString()).isEqualTo("SEALED");
        assertThat(expect(status(id), 200).get("authorizationRecoveryBlocked").asBoolean()).isFalse();
        verify(challenge).beginProofUpload(any(), any());
    }

    @Test
    void conflictBlocksAutomaticRecoveryWithoutDisclosingCauseOrReusingKey() throws Exception {
        UUID id = authorize();
        UUID otherTask = UUID.randomUUID();
        allow(otherTask, null);
        UUID otherId = UUID.fromString(expect(create(otherTask, UUID.randomUUID()), 201).get("attemptId").asString());
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 1));
        respondWith(BeginProofUploadOutcome.OPERATION_ID_CONFLICT);
        expect(finish(request, finishKey), 202);
        expect(finish(request, finishKey), 202);
        JsonNode blocked = expect(status(id), 200);
        assertThat(blocked.get("authorizationRecoveryBlocked").asBoolean()).isTrue();
        assertThat(blocked.toString()).doesNotContain("authorizationBlockReason", "OPERATION_ID_CONFLICT");
        FinishCaptureRequest otherRequest = signedFinish(readyToFinish(otherId, 1));
        error(finish(otherRequest, finishKey), 409, "idempotency_conflict");
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        error(finish(otherRequest, finishKey), 409, "idempotency_conflict");
        error(finish(otherRequest, UUID.randomUUID()), 409, "task_deadline_passed");
        assertOpenFinal(otherId);
        verify(challenge).beginProofUpload(any(), any());
    }

    @Test
    void lateChallengeDenialKeepsSealedTimeOnReplay() throws Exception {
        UUID id = authorize();
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 5));
        when(clock.instant()).thenReturn(NOW.plusSeconds(58));
        doAnswer(call -> {
            BeginProofUploadRequest command = call.getArgument(0);
            when(clock.instant()).thenReturn(NOW.plusSeconds(62));
            return BeginProofUploadResponse.newBuilder().setOperationId(command.getOperationId())
                .setOutcome(BeginProofUploadOutcome.TASK_DEADLINE_PASSED).build();
        }).when(challenge).beginProofUpload(any(), any());
        error(finish(request, finishKey), 409, "proof_upload_denied");
        error(finish(request, finishKey), 409, "proof_upload_denied");
        JsonNode failed = expect(status(id), 200);
        assertThat(failed.get("failureCode").asString()).isEqualTo("TASK_DEADLINE_PASSED");
        assertThat(failed.get("sealedAt").asString()).isEqualTo(NOW.plusSeconds(58).toString());
        assertThat(failed.has("submissionId")).isFalse();
        verify(challenge).beginProofUpload(any(), any());
    }

    @Test
    void sealsDuringGraceWithIssuedFinal() throws Exception {
        UUID id = authorize();
        jdbc.update("update video_capture_attempts set max_duration_seconds=15 where id=?", id);
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 1));
        when(clock.instant()).thenReturn(NOW.plusSeconds(18));
        respondWith(BeginProofUploadOutcome.TASK_UNAVAILABLE);
        error(finish(request, finishKey), 409, "proof_upload_denied");
        JsonNode failed = expect(status(id), 200);
        assertThat(failed.get("failureCode").asString()).isEqualTo("TASK_UNAVAILABLE");
        assertThat(failed.get("sealedAt").asString()).isEqualTo(NOW.plusSeconds(18).toString());
    }

    @Test
    void rejectsFinishAtExactInactivityBoundary() throws Exception {
        UUID id = authorize();
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 1));
        when(clock.instant()).thenReturn(NOW.plusSeconds(40));
        error(finish(request, finishKey), 409, "capture_timeout");
        verify(challenge, never()).beginProofUpload(any(), any());
        assertOpenFinal(id);
    }

    @Test
    void checksFinishDeadlineAfterLockAndRespectsSavedGrace(@Autowired DeviceLock lock) throws Exception {
        UUID id = authorize();
        jdbc.update("""
            update video_capture_attempts set max_duration_seconds=15,
                capture_settings=capture_settings || '{"finishGracePeriodSeconds":5}' where id=?
            """, id);
        FinishCaptureRequest request = signedFinish(readyToFinish(id, 1));
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<HttpResponse<String>> delayed = lock.holdUntil(device, NOW.plusSeconds(20),
                () -> finish(request, finishKey), worker);
            error(delayed.get(), 409, "capture_timeout");
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        error(finish(request, finishKey), 409, "task_deadline_passed");
        verify(challenge, never()).beginProofUpload(any(), any());
        assertOpenFinal(id);
    }

    @Test
    void rejectsWrongOwnerDeviceSignaturePromptAndIncompleteManifest() throws Exception {
        UUID id = authorize();
        CaptureManifest manifest = readyToFinish(id, 2);
        FinishCaptureRequest body = signedFinish(manifest);
        String path = "/" + id + "/finish";
        error(post(request(path), body), 400, "invalid_request");
        error(post(request(path).header("Idempotency-Key", finishKey.toString())
            .setHeader("Authorization", token(UUID.randomUUID())), body), 404, "capture_attempt_not_found");
        error(finish(new FinishCaptureRequest(manifest, sign("VIDEO_PROOF_CAPTURE_START_V1", id, null, null)),
            finishKey), 422, "invalid_device_signature");
        CaptureManifest wrongDevice = new CaptureManifest(id, UUID.randomUUID(), manifest.finalPromptId(), 2,
            20000L, 500L, manifest.lastCommitmentHash(), manifest.parts());
        error(finish(signedFinish(wrongDevice), finishKey), 422, "invalid_manifest");
        error(finish(signedFinish(withPrompt(manifest, UUID.randomUUID())), finishKey), 409, "invalid_capture_state");
        CaptureManifest missingInit = new CaptureManifest(id, device, manifest.finalPromptId(), 1, 20000L, 400L,
            manifest.lastCommitmentHash(), manifest.parts().subList(1, 3));
        error(finish(signedFinish(missingInit), finishKey), 422, "invalid_manifest");
        CaptureManifest onlyInit = new CaptureManifest(id, device, manifest.finalPromptId(), 0, 0L, 100L,
            manifest.parts().getFirst().commitmentHash(), List.of(manifest.parts().getFirst()));
        error(finish(signedFinish(onlyInit), finishKey), 400, "invalid_request");
        jdbc.update("update trusted_capture_devices set status='REVOKED', revoked_at=now() where id=?", device);
        error(finish(body, finishKey), 409, "device_revoked");
        assertOpenFinal(id);
        verify(challenge, never()).beginProofUpload(any(), any());
    }

    /** Создаёт реальную цепочку от init до последней части и получает FINAL. */
    private CaptureManifest readyToFinish(UUID id, int mediaCount) throws Exception {
        completeFirstAction(id);
        List<Part> parts = new ArrayList<>();
        SignedPart previous = part(id, -1, 100, 0, null);
        expect(commit(id, previous), 200);
        Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
        parts.add(new Part(-1, url.encodeToString(previous.hash())));
        for (int i = 0; i < mediaCount; i++) {
            when(clock.instant()).thenReturn(NOW.plusSeconds((i + 1) * 10L));
            previous = part(id, i, 200, 10000, previous.hash());
            expect(commit(id, previous), 200);
            parts.add(new Part(i, url.encodeToString(previous.hash())));
        }
        UUID promptId = UUID.fromString(expect(finalPrompt(id), 200).at("/prompt/promptId").asString());
        return new CaptureManifest(id, device, promptId, mediaCount, mediaCount * 10000L,
            100L + mediaCount * 200L, parts.getLast().commitmentHash(), parts);
    }

    /** Меняет только ID второго действия для проверки отказа и конфликта ключа. */
    private CaptureManifest withPrompt(CaptureManifest manifest, UUID promptId) {
        return new CaptureManifest(manifest.attemptId(), device, promptId, manifest.mediaPartCount(),
            manifest.totalDurationMs(), manifest.totalBytes(), manifest.lastCommitmentHash(), manifest.parts());
    }

    /** Формирует байты на стороне тестового клиента независимо от серверного валидатора. */
    private FinishCaptureRequest signedFinish(CaptureManifest manifest) throws Exception {
        Base64.Decoder decoder = Base64.getUrlDecoder();
        Signature signer = signer("VIDEO_PROOF_FINISH_V1");
        signer.update(uuid(manifest.attemptId()));
        signer.update(uuid(manifest.deviceId()));
        signer.update(uuid(manifest.finalPromptId()));
        signer.update(ByteBuffer.allocate(20).putInt(manifest.mediaPartCount()).putLong(manifest.totalDurationMs())
            .putLong(manifest.totalBytes()).array());
        signer.update(decoder.decode(manifest.lastCommitmentHash()));
        signer.update(ByteBuffer.allocate(4).putInt(manifest.parts().size()).array());
        for (Part part : manifest.parts()) {
            signer.update(ByteBuffer.allocate(4).putInt(part.partNumber()).array());
            signer.update(decoder.decode(part.commitmentHash()));
        }
        return new FinishCaptureRequest(manifest, Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()));
    }

    /** Выполняет HTTP-вызов с ключом, созданным отдельно от подписанного манифеста. */
    private HttpResponse<String> finish(FinishCaptureRequest body, UUID keyId) throws Exception {
        return post(request("/" + body.manifest().attemptId() + "/finish")
            .header("Idempotency-Key", keyId.toString()), body);
    }

    /** Проверяет отсутствие частичной фиксации после отказа или отката. */
    private void assertOpenFinal(UUID id) {
        assertThat(jdbc.queryForObject("""
            select a.state='CAPTURING' and a.sealed_at is null and a.finish_operation_id is null
                and a.pending_submission_id is null and a.begin_operation_id is null and a.signed_manifest is null
                and p.completed_at is null
              from video_capture_attempts a join capture_prompts p on p.attempt_id=a.id
             where a.id=? and p.phase='FINAL'
            """, Boolean.class, id)).isTrue();
    }

    /** Ответ без разрешения сохраняет исходный идентификатор команды. */
    private void respondWith(BeginProofUploadOutcome outcome) {
        doAnswer(call -> {
            BeginProofUploadRequest command = call.getArgument(0);
            return BeginProofUploadResponse.newBuilder().setOperationId(command.getOperationId())
                .setOutcome(outcome).build();
        }).when(challenge).beginProofUpload(any(), any());
    }

    /** Воспроизводит ответ Challenge с полным снимком задания версии 1. */
    private BeginProofUploadResponse permission(BeginProofUploadRequest command, UUID challengeId) {
        ProofTaskSnapshot snapshot = ProofTaskSnapshot.newBuilder().setDayNumber(2).setExerciseId(2).setVariationId(4)
            .setExerciseName("Push-ups").setVariationName("Narrow grip").setDescription("Narrow hand position")
            .setInstructions("Place palms closer than shoulder width.")
            .setTarget(ProofTaskTarget.newBuilder().setMetric("REPETITIONS").setValue(20).setUnit("REP")).build();
        ProofUploadAuthorization authorization = ProofUploadAuthorization.newBuilder()
            .setAuthorizationId(UUID.randomUUID().toString()).setParticipantId(UUID.randomUUID().toString())
            .setChallengeId(challengeId.toString()).setTaskId(command.getTaskId()).setSubmissionId(command.getSubmissionId())
            .setUploadStartedAt(Timestamp.newBuilder().setSeconds(clock.instant().getEpochSecond()))
            .setTaskDeadlineAt(Timestamp.newBuilder().setSeconds(NOW.plusSeconds(60).getEpochSecond()))
            .setUploadDeadlineAt(Timestamp.newBuilder().setSeconds(NOW.plusSeconds(3660).getEpochSecond()))
            .setTaskSnapshotVersion(1).setTaskSnapshot(snapshot).build();
        return BeginProofUploadResponse.newBuilder().setOperationId(command.getOperationId())
            .setOutcome(BeginProofUploadOutcome.AUTHORIZED).setAuthorization(authorization).build();
    }

    /** Получает и сразу подтверждает INITIAL без искусственного ожидания. */
    private void completeFirstAction(UUID id) throws Exception {
        UUID promptId = UUID.fromString(expect(start(id), 200).at("/prompt/promptId").asString());
        expect(complete(id, promptId), 200);
    }

    /** Отправляет init и первый десятисекундный фрагмент с реальными подписями. */
    private SignedPart firstMedia(UUID id) throws Exception {
        SignedPart init = part(id, -1, 100, 0, null);
        expect(commit(id, init), 200);
        SignedPart media = part(id, 0, 200, 10000, init.hash());
        when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        expect(commit(id, media), 200);
        return media;
    }

    /** Подписывает команду отдельно от остальных операций TVP1. */
    private HttpResponse<String> finalPrompt(UUID id) throws Exception {
        return post(request("/" + id + "/final-prompt"),
            Map.of("signature", sign("VIDEO_PROOF_FINAL_PROMPT_V1", id, null, null)));
    }

    private record SignedPart(ObjectNode body, byte[] hash) {
    }

    /** Независимая сборка тела и подписи клиента, включая явный null для init. */
    private SignedPart part(UUID id, int number, long size, int duration, byte[] previous) throws Exception {
        Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
        byte[] file = MessageDigest.getInstance("SHA-256").digest(uuid(UUID.randomUUID()));
        ByteBuffer bytes = ByteBuffer.allocate(256);
        bytes.put("VIDEO_PROOF_COMMITMENT_V1".getBytes(StandardCharsets.US_ASCII)).put(uuid(id)).put(uuid(device))
            .putInt(number).putLong(size).putInt(duration).put(file);
        if (previous == null) {
            bytes.put((byte) 0);
        } else {
            bytes.put((byte) 1).put(previous);
        }
        Signature signature = signer("");
        signature.update(bytes.flip());
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(Arrays.copyOf(bytes.array(), bytes.limit()));
        ObjectNode body = json.createObjectNode().put("partNumber", number).put("sizeBytes", size)
            .put("durationMs", duration).put("sha256", url.encodeToString(file))
            .put("signature", url.encodeToString(signature.sign()));
        if (previous == null) {
            body.putNull("previousCommitmentHash");
        } else {
            body.put("previousCommitmentHash", url.encodeToString(previous));
        }
        return new SignedPart(body, hash);
    }

    private HttpResponse<String> commit(UUID id, SignedPart part) throws Exception {
        return post(request("/" + id + "/commitments"), part.body());
    }

    private void assertSql(int count) {
        assertThat(SqlTrace.statements).hasSize(count);
        SqlTrace.statements.clear();
    }

    private UUID authorize() throws Exception {
        JsonNode response = expect(create(task, operation), 201);
        SqlTrace.statements.clear();
        return UUID.fromString(response.get("attemptId").asString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + API + path))
            .timeout(Duration.ofSeconds(12)).header("Authorization", bearer).header("Content-Type", "application/json");
    }

    private HttpResponse<String> create(UUID taskId, UUID keyId) throws Exception {
        return create(taskId, keyId, device);
    }

    private HttpResponse<String> create(UUID taskId, UUID keyId, UUID deviceId) throws Exception {
        return post(request("").header("Idempotency-Key", keyId.toString()), Map.of("taskId", taskId, "deviceId", deviceId));
    }

    private HttpResponse<String> start(UUID id) throws Exception {
        return post(request("/" + id + "/start"), Map.of("signature", sign("VIDEO_PROOF_CAPTURE_START_V1", id, null, null)));
    }

    private HttpResponse<String> complete(UUID id, UUID promptId) throws Exception {
        return post(request("/" + id + "/prompts/" + promptId + "/complete"),
            Map.of("signature", sign("VIDEO_PROOF_PROMPT_COMPLETE_V1", id, promptId, null)));
    }

    private HttpResponse<String> abort(UUID id, String reason) throws Exception {
        return post(request("/" + id + "/abort"), Map.of("reason", reason,
            "signature", sign("VIDEO_PROOF_ABORT_V1", id, null, reason)));
    }

    private HttpResponse<String> status(UUID id) throws Exception {
        Signature signer = signer("VIDEO_PROOF_REQUEST_V1");
        signer.update((byte) 11);
        signer.update(uuid(device));
        signer.update(uuid(id));
        signer.update(MessageDigest.getInstance("SHA-256").digest());
        HttpRequest get = request("/" + id).header("X-Device-Id", device.toString())
            .header("X-Device-Signature", Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()))
            .GET().build();
        return client.send(get, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpRequest.Builder request, Object body) throws Exception {
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private Signature signer(String prefix) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update(prefix.getBytes(StandardCharsets.US_ASCII));
        return signer;
    }

    private String sign(String prefix, UUID id, UUID promptId, String reason) throws Exception {
        Signature signer = signer(prefix);
        signer.update(uuid(id));
        if (promptId != null) {
            signer.update(uuid(promptId));
        }
        signer.update(uuid(device));
        if (reason != null) {
            signer.update(reason.getBytes(StandardCharsets.US_ASCII));
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
    }

    private byte[] uuid(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private JsonNode expect(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return json.readTree(response.body());
    }

    private void error(HttpResponse<String> response, int status, String code) {
        assertThat(expect(response, status).at("/error/code").asString()).isEqualTo(code);
    }
}
