package io.github.returnaction.fitness.videoproof.capture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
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
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.github.returnaction.fitness.videoproof.capture.scheduler.CaptureAttemptCleanupJob;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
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
    private final HttpClient client = HttpClient.newHttpClient();
    private KeyPair key;
    private String bearer;

    @BeforeEach
    void prepare() throws Exception {
        when(clock.instant()).thenReturn(NOW);
        allow(task, null);
        key = register(device);
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256),
            new JWTClaimsSet.Builder().subject(user.toString()).build());
        jwt.sign(new ECDSASigner(new ECKeyGenerator(Curve.P_256).generate()));
        bearer = "Bearer " + jwt.serialize();
        SqlTrace.statements.clear();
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
