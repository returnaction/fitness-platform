package io.github.returnaction.fitness.videoproof.preparation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly;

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
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobCreation;
import io.github.returnaction.fitness.videoproof.review.service.ReviewOutbox;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeUnavailableException;
import io.github.returnaction.fitness.videoproof.preparation.exception.TaskNotFoundException;
import io.github.returnaction.fitness.videoproof.preparation.repository.TaskPreparationRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Проверяет чтение задания от HTTP до PostgreSQL с управляемыми часами и без фоновой очистки. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "video-proof.max-duration-seconds=420")
class TaskPreparationIntegrationTest {

    private static final Instant DAY_END = Instant.parse("2026-12-13T16:05:00Z");
    private static final Instant UPLOAD_END = DAY_END.plusSeconds(3600);
    private static final Instant NOW = DAY_END.minusSeconds(30);
    private static final long BUDGET_END = NOW.plusSeconds(7).toEpochMilli();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    /** Приложение и Liquibase используют только одноразовую БД. */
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

    /** Фиксирует только SQL приложения в потоке Tomcat, без данных фикстур и параметров. */
    public static class SqlTrace implements StatementInspector {
        static final Queue<String> statements = new ConcurrentLinkedQueue<>();

        @Override
        public String inspect(String sql) {
            assertThat(isActualTransactionActive()).isTrue();
            assertThat(isCurrentTransactionReadOnly()).isTrue();
            statements.add(sql);
            return sql;
        }
    }

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private ChallengeAccessClient challengeAccessClient;
    // В этом контексте SqlTrace требует read-only для каждого запроса, включая стартовые.
    @MockitoBean
    private ProcessingJobCreation processingJobCreation;
    @MockitoBean
    private ReviewOutbox reviewOutbox;
    @MockitoSpyBean
    private TaskPreparationRepository taskPreparationRepo;

    private final UUID userId = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();
    private final UUID otherPlayer = UUID.randomUUID();
    private final UUID requestId = UUID.randomUUID();

    @BeforeEach
    void configureClock() {
        when(clock.instant()).thenReturn(NOW);
    }

    @Test
    void readsFreshAccessOutsideTransactionAndUsesChallengeTimeAndConfiguredLimit() throws Exception {
        UUID otherTaskId = UUID.randomUUID();
        seal(userId, otherTaskId);
        Instant checkedAt = NOW.plusNanos(123000);
        when(challengeAccessClient.checkTaskAccess(userId, taskId, BUDGET_END)).thenAnswer(invocation -> {
            assertThat(isActualTransactionActive()).isFalse();
            return allowed(checkedAt);
        });

        ObjectNode expected = response("PREVIEW", checkedAt).put("maxDurationSeconds", 420);
        assertThat(prepare(userId, 200)).isEqualTo(expected);
        verifySingleCheck();
        assertThat(jdbc.queryForObject("select count(*) from video_capture_attempts where task_id = ?",
            Long.class, taskId)).isZero();

        UUID attempt = seal(userId);
        assertThat(prepare(userId, 200)).isEqualTo(
            response("WAIT_FOR_AUTHORIZATION", NOW).put("attemptId", attempt.toString()));
        verifyNoMoreInteractions(challengeAccessClient);
    }

    /** После потери PREVIEW повтор учитывает утрату права участия за время между запросами. */
    @Test
    void retriesLostPreviewAgainstFreshAccessWithoutCreatingAnAttempt() throws Exception {
        CheckTaskAccessResponse denied = CheckTaskAccessResponse.newBuilder()
            .setDecision(TaskAccessDecision.UNAVAILABLE).setServerTime(timestamp(NOW.plusSeconds(1))).build();
        when(challengeAccessClient.checkTaskAccess(userId, taskId, BUDGET_END)).thenReturn(allowed(NOW), denied);

        assertThat(prepare(userId, 200)).isEqualTo(response("PREVIEW", NOW).put("maxDurationSeconds", 420));
        verifySingleCheck();
        clearInvocations(challengeAccessClient);
        assertError(409, "task_unavailable");
        verifySingleCheck();
        assertThat(jdbc.queryForObject("select count(*) from video_capture_attempts where task_id = ?",
            Long.class, taskId)).isZero();
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,task_unavailable", "DEADLINE_PASSED,task_deadline_passed"})
    void reportsAccessDecision(TaskAccessDecision decision, String code) throws Exception {
        when(challengeAccessClient.checkTaskAccess(userId, taskId, BUDGET_END)).thenReturn(
            CheckTaskAccessResponse.newBuilder().setDecision(decision).setServerTime(timestamp(NOW)).build());
        assertError(409, code);
        verifySingleCheck();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hidesMissingTaskAndAnotherPlayersProof(boolean otherProofExists) throws Exception {
        if (otherProofExists) {
            seal(otherPlayer);
        }
        when(challengeAccessClient.checkTaskAccess(userId, taskId, BUDGET_END))
            .thenThrow(new TaskNotFoundException(new IllegalStateException("internal diagnostic")));
        JsonNode expected = objectMapper.readTree("""
            {
                "error": {
                    "code": "task_not_found",
                    "message": "Task not found.",
                    "details": [],
                    "requestId": "%s"
                }
            }
            """.formatted(requestId));
        assertThat(prepare(userId, 404)).isEqualTo(expected);
        verifySingleCheck();
    }

    @Test
    void dependencyFailureDoesNotAuthorizeCapture() throws Exception {
        when(challengeAccessClient.checkTaskAccess(userId, taskId, BUDGET_END))
            .thenThrow(new ChallengeUnavailableException(new IllegalStateException("internal diagnostic")));
        assertError(503, "service_unavailable");
        verifySingleCheck();
    }

    @Test
    void localReadFailureStopsBeforeChallenge() throws Exception {
        doThrow(new DataAccessResourceFailureException("internal diagnostic"))
            .when(taskPreparationRepo).findBlockingAttempt(userId, taskId);
        assertErrorBody(send(userId, 503), "service_unavailable");
        verifyNoInteractions(challengeAccessClient);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void activeAttemptBlocksAnotherRecording(boolean capturing) throws Exception {
        UUID attempt = authorize(userId);
        if (capturing) {
            start(attempt);
        }
        assertError(409, "capture_already_active");
        verifyNoInteractions(challengeAccessClient);
    }

    @Test
    void twoPlayersSeeTheirOwnSealedAttemptsEvenWhenRecoveryIsBlocked() throws Exception {
        UUID mine = seal(userId);
        UUID theirs = seal(otherPlayer);
        jdbc.update("""
            update video_capture_attempts set authorization_block_reason = 'SERVICE_ACCESS_DENIED'
             where id = ?
            """, mine);

        assertThat(prepare(userId, 200)).isEqualTo(
            response("WAIT_FOR_AUTHORIZATION", NOW).put("attemptId", mine.toString()));
        assertThat(prepare(otherPlayer, 200)).isEqualTo(
            response("WAIT_FOR_AUTHORIZATION", NOW).put("attemptId", theirs.toString()));
        verifyNoInteractions(challengeAccessClient);
    }

    @Test
    void resumesAfterDayEndUntilExactUploadDeadlineThenWaitsForProof() throws Exception {
        UUID attempt = beginSubmission();
        Instant afterDayEnd = DAY_END.plusSeconds(1);
        Instant before = UPLOAD_END.minusNanos(1000);
        when(clock.instant()).thenReturn(afterDayEnd, before, UPLOAD_END, UPLOAD_END.plusSeconds(1));
        for (Instant checkedAt : List.of(afterDayEnd, before)) {
            assertThat(prepare(userId, 200)).isEqualTo(response("RESUME_UPLOAD", checkedAt)
                .put("attemptId", attempt.toString())
                .put("uploadDeadlineAt", UPLOAD_END.toString()));
        }
        assertThat(prepare(userId, 200)).isEqualTo(response("VERIFYING", UPLOAD_END));
        assertThat(prepare(userId, 200)).isEqualTo(response("VERIFYING", UPLOAD_END.plusSeconds(1)));
        verifyNoInteractions(challengeAccessClient);
    }

    @Test
    void interruptionsAllowPreviewAndDoNotHideLaterVerifiedSubmission() throws Exception {
        UUID aborted = authorize(userId);
        jdbc.update("update video_capture_attempts set state = 'ABORTED', finished_at = now() where id = ?", aborted);
        UUID interrupted = authorize(userId);
        start(interrupted);
        failAttempt(interrupted, "CAMERA_INTERRUPTED");

        when(challengeAccessClient.checkTaskAccess(userId, taskId, BUDGET_END)).thenReturn(allowed(NOW));
        assertThat(prepare(userId, 200)).isEqualTo(response("PREVIEW", NOW).put("maxDurationSeconds", 420));
        verifySingleCheck();

        UUID attempt = beginSubmission();
        jdbc.update("update video_submissions set state = 'VERIFYING' where capture_attempt_id = ?", attempt);
        assertThat(prepare(userId, 200)).isEqualTo(response("VERIFYING", NOW));

        jdbc.update("""
            update video_submissions set state = 'UPLOADED', uploaded_at = upload_deadline_at + interval '1 second'
             where capture_attempt_id = ?
            """, attempt);
        jdbc.update("update video_capture_attempts set state = 'COMPLETED', finished_at = now() where id = ?", attempt);
        when(clock.instant()).thenReturn(UPLOAD_END.plusSeconds(2));
        assertThat(prepare(userId, 200)).isEqualTo(response("UPLOADED", UPLOAD_END.plusSeconds(2)));
        verifyNoMoreInteractions(challengeAccessClient);
    }

    @ParameterizedTest
    @CsvSource({
        "TASK_NOT_FOUND,proof_upload_denied",
        "TASK_UNAVAILABLE,proof_upload_denied",
        "TASK_DEADLINE_PASSED,proof_upload_denied",
        "UPLOAD_DEADLINE_PASSED,upload_deadline_passed",
        "INTEGRITY_CHECK_FAILED,integrity_check_failed"
    })
    void mapsFinalFailuresWithoutNewAccess(String failure, String code) throws Exception {
        UUID attempt;
        if (failure.startsWith("TASK_")) {
            attempt = seal(userId);
        } else {
            attempt = beginSubmission();
            jdbc.update("""
                update video_submissions set state = 'FAILED', failed_at = now(), failure_code = ?
                 where capture_attempt_id = ?
                """, failure, attempt);
        }
        failAttempt(attempt, failure);
        when(clock.instant()).thenReturn(UPLOAD_END.plusSeconds(5));
        assertError(409, code);
        verifyNoInteractions(challengeAccessClient);
    }

    /**
     * Синтетическая проверка порядка. При расхождении часов даже более поздняя
     * метка прерывания не должна скрыть передачу, как при сортировке только по created_at.
     */
    @Test
    void submissionWinsOverInterruptedHistoryDespiteClockSkew() throws Exception {
        UUID attempt = beginSubmission();
        jdbc.update("""
            insert into video_capture_attempts (
                id, user_id, challenge_id, task_id, device_id, start_operation_id, state, max_duration_seconds,
                fragment_duration_seconds, capture_settings, task_deadline_at, last_activity_at, finished_at,
                version, created_at, updated_at
            )
            select gen_random_uuid(), user_id, challenge_id, task_id, device_id, gen_random_uuid(), 'ABORTED',
                   600, 10, '{}', task_deadline_at, stamp, stamp, 1, stamp, stamp
              from video_capture_attempts cross join generate_series(1, 100) as history(n)
              cross join lateral (
                  select created_at + (n % 2) * interval '1 microsecond' as stamp
              ) as interruption
             where id = ?
            """, attempt);
        assertThat(prepare(userId, 200)).isEqualTo(response("RESUME_UPLOAD", NOW)
            .put("attemptId", attempt.toString())
            .put("uploadDeadlineAt", UPLOAD_END.toString()));
        verifyNoInteractions(challengeAccessClient);
    }

    /** Одна проверка допуска именно для игрока из Bearer и задания из пути. */
    private void verifySingleCheck() {
        verify(challengeAccessClient).checkTaskAccess(userId, taskId, BUDGET_END);
        verifyNoMoreInteractions(challengeAccessClient);
    }

    /** Сравнение полного JSON исключает лишние поля и явные null. */
    private ObjectNode response(String action, Instant serverTime) {
        return objectMapper.createObjectNode()
            .put("taskId", taskId.toString())
            .put("nextAction", action)
            .put("serverTime", serverTime.toString())
            .put("deadlineAt", DAY_END.toString());
    }

    private void assertError(int status, String code) throws Exception {
        assertErrorBody(prepare(userId, status), code);
    }

    private void assertErrorBody(JsonNode body, String code) {
        assertThat(body.toString()).doesNotContain("internal diagnostic");
        JsonNode error = body.get("error");
        assertThat(error.get("code").asString()).isEqualTo(code);
        assertThat(error.get("message").asString()).isNotBlank();
        assertThat(UUID.fromString(error.get("requestId").asString())).isNotNull();
    }

    /** Каждый запрос выполняет один SELECT без изменений и блокировки строк. */
    private JsonNode prepare(UUID player, int status) throws Exception {
        SqlTrace.statements.clear();
        JsonNode body = send(player, status);
        assertThat(SqlTrace.statements).singleElement().satisfies(sql -> assertThat(sql.stripLeading())
            .startsWithIgnoringCase("select ")
            .containsIgnoringCase("video_capture_attempts")
            .containsIgnoringCase("left join video_submissions")
            .doesNotContainIgnoringCase("for update", "insert ", "update ", "delete "));
        return body;
    }

    /** Передаёт подложный X-User-Id вместе с настоящим для теста субъектом JWT. */
    private JsonNode send(UUID player, int status) throws Exception {
        SignedJWT jwt = new SignedJWT(
            new JWSHeader(JWSAlgorithm.ES256),
            new JWTClaimsSet.Builder().subject(player.toString()).build()
        );
        jwt.sign(new ECDSASigner(new ECKeyGenerator(Curve.P_256).generate()));
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof/tasks/" + taskId + "/preparation");
        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer " + jwt.serialize())
            .header("X-Request-Id", requestId.toString())
            .header("X-User-Id", otherPlayer.toString())
            .header("X-Request-Deadline-Millis", Long.toString(BUDGET_END))
            .GET().build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> result = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(result.statusCode()).isEqualTo(status);
            return objectMapper.readTree(result.body());
        }
    }

    private CheckTaskAccessResponse allowed(Instant checkedAt) {
        return CheckTaskAccessResponse.newBuilder()
            .setDecision(TaskAccessDecision.ALLOWED)
            .setChallengeId(UUID.randomUUID().toString())
            .setServerTime(timestamp(checkedAt))
            .setDeadlineAt(timestamp(DAY_END))
            .build();
    }

    private Timestamp timestamp(Instant value) {
        return Timestamp.newBuilder().setSeconds(value.getEpochSecond()).setNanos(value.getNano()).build();
    }

    private UUID authorize(UUID player) {
        return authorize(player, taskId);
    }

    /** Создаёт устройство и разрешённую попытку только в тестовой базе. */
    private UUID authorize(UUID player, UUID selectedTaskId) {
        UUID device = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        jdbc.update("""
            insert into trusted_capture_devices
                (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
            values (?, ?, 'test', sha256(uuid_send(?)), 'ACTIVE', 'LOCAL', now())
            """, device, player, device);
        jdbc.update("""
            insert into video_capture_attempts (
                id, user_id, challenge_id, task_id, device_id, start_operation_id, state, max_duration_seconds,
                fragment_duration_seconds, capture_settings, task_deadline_at, last_activity_at, version,
                created_at, updated_at
            ) values (?, ?, gen_random_uuid(), ?, ?, gen_random_uuid(), 'AUTHORIZED', 600, 10, '{}',
                      ?::timestamptz, now(), 1, now(), now())
            """, attempt, player, selectedTaskId, device, DAY_END.toString());
        return attempt;
    }

    private void start(UUID attempt) {
        jdbc.update("update video_capture_attempts set state = 'CAPTURING', started_at = now() where id = ?", attempt);
    }

    private UUID seal(UUID player) {
        return seal(player, taskId);
    }

    /** Снимок после фиксации манифеста и до получения разрешения. */
    private UUID seal(UUID player, UUID selectedTaskId) {
        UUID attempt = authorize(player, selectedTaskId);
        start(attempt);
        jdbc.update("""
            update video_capture_attempts
               set state = 'SEALED', sealed_at = now(), signed_manifest = 'manifest',
                   finish_operation_id = gen_random_uuid(), pending_submission_id = gen_random_uuid(),
                   begin_operation_id = gen_random_uuid()
             where id = ?
            """, attempt);
        return attempt;
    }

    private void failAttempt(UUID attempt, String failure) {
        jdbc.update("""
            update video_capture_attempts set state = 'FAILED', failure_code = ?, finished_at = now() where id = ?
            """, failure, attempt);
    }

    /** У разрешённой передачи срок загрузки сохраняется независимо от момента GET. */
    private UUID beginSubmission() {
        UUID attempt = seal(userId);
        jdbc.update("update video_capture_attempts set state = 'UPLOAD_STARTED' where id = ?", attempt);
        jdbc.update("""
            insert into video_submissions (
                id, capture_attempt_id, authorization_id, user_id, challenge_id, participant_id, task_id,
                task_snapshot, task_snapshot_version, state, task_deadline_at, upload_started_at,
                upload_deadline_at, version, created_at, updated_at
            )
            select pending_submission_id, id, gen_random_uuid(), user_id, challenge_id, gen_random_uuid(), task_id,
                   '{}', 1, 'UPLOADING', task_deadline_at, task_deadline_at - interval '1 minute',
                   task_deadline_at + interval '1 hour', 1, now(), now()
              from video_capture_attempts where id = ?
            """, attempt);
        return attempt;
    }
}
