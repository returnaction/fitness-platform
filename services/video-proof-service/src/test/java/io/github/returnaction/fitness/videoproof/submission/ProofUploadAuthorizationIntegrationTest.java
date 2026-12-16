package io.github.returnaction.fitness.videoproof.submission;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.AUTHORIZED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.UPLOAD_ALREADY_STARTED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.FAILED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.SEALED;
import static io.github.returnaction.fitness.videoproof.capture.entity.CaptureAttemptState.UPLOAD_STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;

import com.google.protobuf.Timestamp;
import com.google.protobuf.util.Timestamps;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskSnapshot;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofTaskTarget;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ProofUploadAuthorization;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.submission.configuration.AuthorizationRecoveryProperties;
import io.github.returnaction.fitness.videoproof.submission.scheduler.UploadAuthorizationRecoveryJob;
import io.github.returnaction.fitness.videoproof.submission.service.AuthorizationResult;
import io.github.returnaction.fitness.videoproof.submission.service.ProofUploadAuthorizationService;
import io.github.returnaction.fitness.videoproof.submission.service.SealedAttempt;
import io.github.returnaction.fitness.videoproof.submission.service.VideoSubmissionTransactions;
import io.grpc.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Обработка уже зафиксированного SEALED. Моделируем только Challenge, часы и запуск планировщика. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@Import(ProofUploadAuthorizationIntegrationTest.AttemptLock.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest
class ProofUploadAuthorizationIntegrationTest {
    private static final Instant SEALED_AT = Instant.parse("2026-12-13T16:04:58Z");
    private static final Instant TASK_DEADLINE = SEALED_AT.plusSeconds(2);
    private static final Instant UPLOAD_DEADLINE = TASK_DEADLINE.plusSeconds(3600);
    private static final Instant STARTED = TASK_DEADLINE.minusMillis(50);
    private static final Instant FIRST_RETRY = SEALED_AT.plusSeconds(15);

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

    /** Не учитывает SQL подготовки данных через JdbcTemplate. */
    public static class SqlTrace implements StatementInspector {
        static final Queue<String> statements = new ConcurrentLinkedQueue<>();

        @Override
        public String inspect(String sql) {
            statements.add(sql);
            return sql;
        }
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private VideoSubmissionTransactions transactions;
    @Autowired private ProofUploadAuthorizationService service;
    @Autowired private UploadAuthorizationRecoveryJob job;
    @MockitoBean private ChallengeAccessClient challenge;
    @MockitoBean private Clock clock;

    private final UUID user = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();
    private final UUID participant = UUID.randomUUID();
    private final UUID authorization = UUID.randomUUID();
    private final UUID tournament = UUID.randomUUID();
    private SealedAttempt attempt;
    private BeginProofUploadRequest request;
    private BeginProofUploadResponse success;

    @BeforeEach
    void prepare() {
        when(clock.instant()).thenReturn(TASK_DEADLINE);
        jdbc.execute("truncate table trusted_capture_devices cascade");
        jdbc.update("""
            insert into trusted_capture_devices(id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
            values(?, ?, 'key', 'fingerprint', 'ACTIVE', 'STRICT', ?)
            """, device, user, java.sql.Timestamp.from(SEALED_AT.minusSeconds(120)));
        attempt = sealed(FIRST_RETRY);
        request = command(attempt);
        success = grant(attempt, authorization);
        SqlTrace.statements.clear();
    }

    /** Вход второй транзакции — попытка с исходными серверными ID и сохранённым манифестом. */
    private SealedAttempt sealed(Instant retryAt) {
        SealedAttempt row = new SealedAttempt(UUID.randomUUID(), user, tournament, UUID.randomUUID(),
            TASK_DEADLINE, UUID.randomUUID(), UUID.randomUUID(), 7);
        jdbc.update("""
            insert into video_capture_attempts(id, user_id, challenge_id, task_id, device_id, start_operation_id,
                finish_operation_id, state, max_duration_seconds, fragment_duration_seconds, capture_settings,
                task_deadline_at, started_at, last_activity_at, sealed_at, signed_manifest, pending_submission_id,
                begin_operation_id, next_authorization_retry_at, version, created_at, updated_at)
            values (?, ?, ?, ?, ?, gen_random_uuid(), gen_random_uuid(), 'SEALED', 600, 10, '{}',
                    ?, ?, ?, ?, 'manifest', ?, ?, ?, 7, ?, ?)
            """, row.attemptId(), user, tournament, row.taskId(), device, java.sql.Timestamp.from(TASK_DEADLINE),
            java.sql.Timestamp.from(SEALED_AT.minusSeconds(55)), java.sql.Timestamp.from(SEALED_AT),
            java.sql.Timestamp.from(SEALED_AT), row.pendingSubmissionId(), row.beginOperationId(),
            retryAt == null ? null : java.sql.Timestamp.from(retryAt),
            java.sql.Timestamp.from(SEALED_AT.minusSeconds(60)), java.sql.Timestamp.from(SEALED_AT));
        return row;
    }

    private BeginProofUploadRequest command(SealedAttempt row) {
        return BeginProofUploadRequest.newBuilder()
            .setOperationId(row.beginOperationId().toString()).setSubmissionId(row.pendingSubmissionId().toString())
            .setUserId(user.toString()).setTaskId(row.taskId().toString()).build();
    }

    private BeginProofUploadResponse outcome(BeginProofUploadOutcome value) {
        return BeginProofUploadResponse.newBuilder().setOperationId(request.getOperationId()).setOutcome(value).build();
    }

    private BeginProofUploadResponse grant(SealedAttempt row, UUID authorizationId) {
        return BeginProofUploadResponse.newBuilder().setOperationId(row.beginOperationId().toString())
            .setOutcome(AUTHORIZED).setAuthorization(ProofUploadAuthorization.newBuilder()
                .setAuthorizationId(authorizationId.toString()).setParticipantId(participant.toString())
                .setChallengeId(tournament.toString()).setSubmissionId(row.pendingSubmissionId().toString())
                .setTaskId(row.taskId().toString())
                .setTaskDeadlineAt(Timestamps.fromMillis(TASK_DEADLINE.toEpochMilli()))
                .setUploadStartedAt(Timestamps.fromMillis(STARTED.toEpochMilli()))
                .setUploadDeadlineAt(Timestamps.fromMillis(UPLOAD_DEADLINE.toEpochMilli()))
                .setTaskSnapshotVersion(1)
                .setTaskSnapshot(ProofTaskSnapshot.newBuilder().setDayNumber(2).setExerciseId(2).setVariationId(4)
                    .setExerciseName("Push-ups").setVariationName("Narrow Grip").setDescription("Exercise")
                    .setInstructions("Instructions")
                    .setTarget(ProofTaskTarget.newBuilder().setValue(20).setMetric("REPETITIONS").setUnit("REP"))))
            .build();
    }

    @Test
    void storesTheOriginalGrantAndSnapshotInThreeStatements() {
        doAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            return success;
        }).when(challenge).beginProofUpload(request, null);
        AuthorizationResult result = service.authorize(attempt, null);
        assertThat(result).isEqualTo(new AuthorizationResult(UPLOAD_STARTED, attempt.pendingSubmissionId(),
            "UPLOADING", STARTED, UPLOAD_DEADLINE));
        assertThat(SqlTrace.statements).satisfiesExactly(
            sql -> assertThat(sql).containsIgnoringCase("for update"),
            sql -> assertThat(sql).containsIgnoringCase("insert into video_submissions"),
            sql -> assertThat(sql).containsIgnoringCase("update video_capture_attempts"));
        assertThat(jdbc.queryForObject("""
            select count(*) from video_submissions s join video_capture_attempts a on a.id = s.capture_attempt_id
             where s.id = ? and s.authorization_id = ? and s.participant_id = ? and s.user_id = ?
               and s.challenge_id = ? and s.task_id = ? and s.task_deadline_at = ?
               and s.version = 1 and s.state = 'UPLOADING' and s.task_snapshot_version = 1
               and s.task_snapshot = '{"dayNumber":2,"exerciseId":2,"variationId":4,"exerciseName":"Push-ups",
                    "variationName":"Narrow Grip","description":"Exercise","instructions":"Instructions",
                    "target":{"metric":"REPETITIONS","value":"20","unit":"REP"}}'::jsonb
               and a.state = 'UPLOAD_STARTED' and a.version = 8 and a.next_authorization_retry_at is null
            """, Integer.class, attempt.pendingSubmissionId(), authorization, participant, user,
            tournament, attempt.taskId(), java.sql.Timestamp.from(TASK_DEADLINE))).isOne();
        assertThat(service.current(attempt)).isEqualTo(result);
        verify(challenge).beginProofUpload(request, null);
        verifyNoMoreInteractions(challenge);
    }

    @Test
    void lateFirstRequestCannotExtendTaskDeadline() {
        when(clock.instant()).thenReturn(TASK_DEADLINE.plusSeconds(2));
        doReturn(outcome(TASK_DEADLINE_PASSED)).when(challenge).beginProofUpload(request, null);
        assertThat(service.authorize(attempt, null).state()).isEqualTo(FAILED);
        assertThat(jdbc.queryForObject("""
            select count(*) from video_capture_attempts where failure_code='TASK_DEADLINE_PASSED'
                and state='FAILED' and sealed_at=? and signed_manifest='manifest'
                and next_authorization_retry_at is null and finished_at=?
            """, Integer.class, java.sql.Timestamp.from(SEALED_AT),
            java.sql.Timestamp.from(TASK_DEADLINE.plusSeconds(2)))).isOne();
        assertThat(submissions()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"UNAVAILABLE", "INTERNAL", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED"})
    void lostReplyCanBeRecoveredWithTheSameCommand(Status.Code code) {
        Map<BeginProofUploadRequest, BeginProofUploadResponse> committed = new HashMap<>();
        doAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            BeginProofUploadRequest key = call.getArgument(0);
            if (committed.putIfAbsent(key, success) == null) {
                throw code.toStatus().asRuntimeException();
            }
            return committed.get(key);
        }).when(challenge).beginProofUpload(any(), any());
        assertThat(service.authorize(attempt, null).state()).isEqualTo(SEALED);
        assertThat(submissions()).isZero();
        when(clock.instant()).thenReturn(FIRST_RETRY.minusNanos(1000));
        job.recover();
        verify(challenge).beginProofUpload(request, null);
        when(clock.instant()).thenReturn(FIRST_RETRY);
        job.recover();
        assertThat(service.current(attempt)).isEqualTo(new AuthorizationResult(UPLOAD_STARTED,
            attempt.pendingSubmissionId(), "UPLOADING", STARTED, UPLOAD_DEADLINE));
        assertThat(committed).containsOnlyKeys(request);
        assertThat(submissions()).isOne();
        verify(challenge, times(2)).beginProofUpload(request, null);
        verifyNoMoreInteractions(challenge);
    }

    @ParameterizedTest
    @CsvSource({"INVALID_ARGUMENT,INVALID_REQUEST", "UNAUTHENTICATED,SERVICE_ACCESS_DENIED",
        "PERMISSION_DENIED,SERVICE_ACCESS_DENIED"})
    void permanentTransportErrorsRequireIntervention(Status.Code code, String reason) {
        doThrow(code.toStatus().asRuntimeException()).when(challenge).beginProofUpload(request, null);
        assertBlocked(reason);
    }

    @ParameterizedTest
    @EnumSource(value = BeginProofUploadOutcome.class, names = {"UPLOAD_ALREADY_STARTED", "OPERATION_ID_CONFLICT"})
    void conflictSurvivesSchedulerRestartUntilTheExactReasonIsCleared(BeginProofUploadOutcome conflict) {
        doReturn(outcome(conflict)).when(challenge).beginProofUpload(request, null);
        assertBlocked(conflict.name());
        assertThat(transactions.unblock(attempt.attemptId(), "INVALID_REQUEST")).isFalse();
        assertThat(transactions.unblock(UUID.randomUUID(), conflict.name())).isFalse();
        assertThat(transactions.unblock(attempt.attemptId(), conflict.name())).isTrue();
        // Запоздалый результат старой версии не устанавливает блокировку повторно.
        assertThat(service.authorize(attempt, null).state()).isEqualTo(SEALED);
        doReturn(success).when(challenge).beginProofUpload(request, null);
        job.recover();
        assertThat(service.current(attempt).submissionStatus()).isEqualTo("VERIFYING");
        assertThat(submissions()).isOne();
    }

    private void assertBlocked(String reason) {
        assertThat(service.authorize(attempt, null).state()).isEqualTo(SEALED);
        assertThat(jdbc.queryForObject("""
            select count(*) from video_capture_attempts where state='SEALED' and authorization_block_reason=?
                and next_authorization_retry_at is null and version=8 and signed_manifest='manifest'
            """, Integer.class, reason)).isOne();
        when(clock.instant()).thenReturn(UPLOAD_DEADLINE.plusSeconds(1));
        new UploadAuthorizationRecoveryJob(transactions, new ProofUploadAuthorizationService(challenge, transactions), 3)
            .recover();
        assertThat(service.current(attempt).state()).isEqualTo(SEALED);
        assertThat(submissions()).isZero();
        verify(challenge).beginProofUpload(request, null);
        verifyNoMoreInteractions(challenge);
    }

    @Test
    void rejectsMalformedGrantOrDenialBeforeApplyingAnyOutcome() {
        ProofUploadAuthorization grant = success.getAuthorization();
        List<BeginProofUploadResponse> invalid = new ArrayList<>(List.of(
            success.toBuilder().clearOutcome().build(),
            success.toBuilder().clearAuthorization().setOutcomeValue(52).build(),
            success.toBuilder().clearAuthorization().build(),
            success.toBuilder().setOutcome(TASK_DEADLINE_PASSED).build(),
            outcome(TASK_DEADLINE_PASSED).toBuilder().setOperationId(UUID.randomUUID().toString()).build()
        ));
        for (ProofUploadAuthorization.Builder damaged : List.of(
            grant.toBuilder().setChallengeId(UUID.randomUUID().toString()),
            grant.toBuilder().setTaskId(UUID.randomUUID().toString()),
            grant.toBuilder().setSubmissionId(UUID.randomUUID().toString()),
            grant.toBuilder().clearAuthorizationId(),
            grant.toBuilder().clearParticipantId(),
            grant.toBuilder().clearUploadStartedAt(),
            grant.toBuilder().setUploadStartedAt(Timestamp.newBuilder().setNanos(-1)),
            grant.toBuilder().setUploadStartedAt(grant.getTaskDeadlineAt()),
            grant.toBuilder().setTaskDeadlineAt(grant.getUploadDeadlineAt()),
            grant.toBuilder().setUploadDeadlineAt(Timestamps.fromMillis(UPLOAD_DEADLINE.toEpochMilli() + 1)),
            grant.toBuilder().setTaskSnapshotVersion(2),
            grant.toBuilder().clearTaskSnapshot(),
            grant.toBuilder().setTaskSnapshot(grant.getTaskSnapshot().toBuilder().clearInstructions()),
            grant.toBuilder().setTaskSnapshot(grant.getTaskSnapshot().toBuilder().clearTarget()))) {
            invalid.add(success.toBuilder().setAuthorization(damaged).build());
        }
        for (BeginProofUploadResponse malformed : invalid) {
            doReturn(malformed).when(challenge).beginProofUpload(request, null);
            assertThat(service.authorize(attempt, null).state()).isEqualTo(SEALED);
            assertThat(transactions.unblock(attempt.attemptId(), "INVALID_AUTHORIZATION_RESPONSE")).isTrue();
            attempt = transactions.claim(3).getFirst();
        }
        assertThat(submissions()).isZero();
    }

    @Test
    void twoWorkersApplyTheSameAuthorizationOnceAndLateResultsDoNotResetProgress() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        doAnswer(call -> {
            barrier.await(10, TimeUnit.SECONDS);
            return success;
        }).when(challenge).beginProofUpload(request, null);
        ProofUploadAuthorizationService second = new ProofUploadAuthorizationService(challenge, transactions);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<AuthorizationResult> firstWorker = pool.submit(() -> service.authorize(attempt, null));
            Future<AuthorizationResult> secondWorker = pool.submit(() -> second.authorize(attempt, null));
            assertThat(firstWorker.get(12, TimeUnit.SECONDS)).isEqualTo(secondWorker.get(12, TimeUnit.SECONDS));
        }
        assertThat(submissions()).isOne();
        when(clock.instant()).thenReturn(UPLOAD_DEADLINE);
        jdbc.update("update video_submissions set state='VERIFYING', version=version+1 where id=?",
            attempt.pendingSubmissionId());
        doReturn(outcome(UPLOAD_ALREADY_STARTED), success, outcome(TASK_DEADLINE_PASSED),
            grant(attempt, UUID.randomUUID())).when(challenge).beginProofUpload(request, null);
        for (int i = 0; i < 3; i++) {
            assertThat(service.authorize(attempt, null)).isEqualTo(new AuthorizationResult(UPLOAD_STARTED,
                attempt.pendingSubmissionId(), "VERIFYING", STARTED, UPLOAD_DEADLINE));
        }
        assertThatThrownBy(() -> service.authorize(attempt, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(jdbc.queryForObject("select version from video_submissions", Integer.class)).isEqualTo(2);
    }

    @Test
    void anAuthorizationIdOwnedByAnotherSubmissionCannotBeAdopted() {
        doReturn(success).when(challenge).beginProofUpload(request, null);
        assertThat(service.authorize(attempt, null).state()).isEqualTo(UPLOAD_STARTED);
        SealedAttempt other = sealed(FIRST_RETRY);
        doReturn(grant(other, authorization)).when(challenge).beginProofUpload(command(other), null);
        assertThat(service.authorize(other, null).state()).isEqualTo(SEALED);
        assertThat(jdbc.queryForObject("select authorization_block_reason from video_capture_attempts where id=?",
            String.class, other.attemptId())).isEqualTo("OPERATION_ID_CONFLICT");
        assertThat(submissions()).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rollsBackInsertOnZeroUpdateOrFailureBeforeUpdate(boolean zeroRows) {
        doReturn(success).when(challenge).beginProofUpload(request, null);
        String action = zeroRows ? "return null;" : "raise exception 'test failure';";
        jdbc.execute("""
            create or replace function fail_start() returns trigger language plpgsql as $$
            begin
                if new.state = 'UPLOAD_STARTED' then %s end if;
                return new;
            end $$
            """.formatted(action));
        jdbc.execute("""
            create trigger fail_start before update on video_capture_attempts
            for each row execute function fail_start()
            """);
        try {
            assertThat(service.authorize(attempt, null).state()).isEqualTo(SEALED);
            assertThat(submissions()).isZero();
            assertThat(jdbc.queryForObject("select version from video_capture_attempts", Integer.class)).isEqualTo(7);
        } finally {
            jdbc.execute("drop trigger fail_start on video_capture_attempts");
        }
        when(clock.instant()).thenReturn(FIRST_RETRY);
        job.recover();
        assertThat(service.current(attempt).submissionId()).isEqualTo(attempt.pendingSubmissionId());
        assertThat(submissions()).isOne();
    }

    /** Второй планировщик использует отдельный контекст, клиент Challenge и пул подключений. */
    @TestPropertySource(properties = "spring.application.name=video-proof-second")
    static class SecondInstance extends ProofUploadAuthorizationIntegrationTest {}

    /** После отката при commit только один из двух планировщиков восстанавливает прежнее разрешение. */
    @Test
    void anotherInstanceRecoversOriginalGrantAfterDeferredCommitFailure() throws Exception {
        when(clock.instant()).thenReturn(STARTED);
        doReturn(success).when(challenge).beginProofUpload(request, null);
        failCommitAfterBothWrites();
        assertThat(submissions()).isZero();
        assertThat(service.current(attempt).state()).isEqualTo(SEALED);

        TestContext second = new TestContextManager(SecondInstance.class).getTestContext();
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            ApplicationContext context = second.getApplicationContext();
            assertThat(context.getBean(JdbcTemplate.class).getDataSource()).isNotSameAs(jdbc.getDataSource());
            when(context.getBean(Clock.class).instant()).thenReturn(FIRST_RETRY);
            when(clock.instant()).thenReturn(FIRST_RETRY);
            ChallengeAccessClient otherClient = context.getBean(ChallengeAccessClient.class);
            CountDownLatch retryStarted = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                assertThat(isActualTransactionActive()).isFalse();
                retryStarted.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                return success;
            }).when(otherClient).beginProofUpload(request, null);
            Future<?> retry = worker.submit(context.getBean(UploadAuthorizationRecoveryJob.class)::recover);
            try {
                assertThat(retryStarted.await(8, TimeUnit.SECONDS)).isTrue();
                job.recover();
                verify(challenge).beginProofUpload(request, null);
                verifyNoMoreInteractions(challenge);
                assertThat(submissions()).isZero();
            } finally {
                release.countDown();
            }
            retry.get(10, TimeUnit.SECONDS);
            verify(otherClient).beginProofUpload(request, null);
            verifyNoMoreInteractions(otherClient);
            assertThat(service.current(attempt)).isEqualTo(new AuthorizationResult(UPLOAD_STARTED,
                attempt.pendingSubmissionId(), "UPLOADING", STARTED, UPLOAD_DEADLINE));
            assertThat(jdbc.queryForList("select authorization_id from video_submissions", UUID.class))
                .containsExactly(authorization);
        } finally {
            second.markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
        }
    }

    /** Отложенный триггер срабатывает на commit. След в sequence сохраняется даже после отката. */
    private void failCommitAfterBothWrites() {
        jdbc.execute("create sequence commit_probe");
        jdbc.execute("""
            create function reject_commit() returns trigger language plpgsql as $$
            begin
                perform nextval('commit_probe');
                raise exception 'test failure at commit';
            end $$
            """);
        jdbc.execute("""
            create constraint trigger reject_commit after update on video_capture_attempts
            deferrable initially deferred for each row when (new.state = 'UPLOAD_STARTED')
            execute function reject_commit()
            """);
        try {
            assertThat(service.authorize(attempt, null).state()).isEqualTo(SEALED);
            assertThat(jdbc.queryForObject("select is_called from commit_probe", Boolean.class)).isTrue();
        } finally {
            jdbc.execute("drop trigger reject_commit on video_capture_attempts");
            jdbc.execute("drop function reject_commit()");
            jdbc.execute("drop sequence commit_probe");
        }
    }

    @Test
    void delayedJobsDoNotStarveBehindTwentyUnavailableOperations() {
        Map<BeginProofUploadRequest, BeginProofUploadResponse> grants = new HashMap<>();
        Set<BeginProofUploadRequest> unavailable = new HashSet<>();
        unavailable.add(request);
        for (int i = 1; i < 100; i++) {
            SealedAttempt row = sealed(FIRST_RETRY.plusMillis(i));
            if (i < 20) {
                unavailable.add(command(row));
            } else {
                grants.put(command(row), grant(row, UUID.randomUUID()));
            }
        }
        Map<BeginProofUploadRequest, Integer> calls = new HashMap<>();
        doAnswer(call -> {
            BeginProofUploadRequest key = call.getArgument(0);
            assertThat(isActualTransactionActive()).isFalse();
            calls.merge(key, 1, Integer::sum);
            if (unavailable.contains(key)) {
                throw Status.UNAVAILABLE.asRuntimeException();
            }
            return grants.get(key);
        }).when(challenge).beginProofUpload(any(), any());
        for (int batch = 0; batch <= 5; batch++) {
            when(clock.instant()).thenReturn(FIRST_RETRY.plusSeconds(1 + batch * 15L));
            job.recover();
            assertThat(submissions()).isEqualTo(Math.min(batch, 4) * 20);
        }
        assertThat(calls).hasSize(100);
        assertThat(calls).allSatisfy((key, count) -> assertThat(count).isEqualTo(unavailable.contains(key) ? 2 : 1));
    }

    @Test
    void schedulerAndClaimRespectBatchSizeAndRecoverAfterCrash(@Autowired ScheduledTaskHolder tasks,
                                                               @Autowired AuthorizationRecoveryProperties settings)
            throws Exception {
        String method = UploadAuthorizationRecoveryJob.class.getName() + ".recover";
        assertThat(tasks.getScheduledTasks()).filteredOn(task -> method.equals(task.toString()))
            .singleElement().satisfies(scheduled -> {
                FixedDelayTask task = (FixedDelayTask) scheduled.getTask();
                assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofSeconds(15));
                assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ZERO);
            });
        assertThat(settings.batchSize()).isEqualTo(20);
        Set<SealedAttempt> expected = new HashSet<>();
        expected.add(attempt);
        for (int i = 1; i < 40; i++) {
            expected.add(sealed(null));
        }
        when(clock.instant()).thenReturn(FIRST_RETRY);
        CyclicBarrier barrier = new CyclicBarrier(2);
        Callable<List<SealedAttempt>> claim = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            return transactions.claim(3);
        };
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<List<SealedAttempt>> first = pool.submit(claim);
            Future<List<SealedAttempt>> second = pool.submit(claim);
            List<SealedAttempt> one = first.get(10, TimeUnit.SECONDS);
            List<SealedAttempt> two = second.get(10, TimeUnit.SECONDS);
            assertThat(one).hasSize(20).doesNotContainAnyElementsOf(two);
            assertThat(two).hasSize(20);
            assertThat(expected).containsAll(one).containsAll(two);
        }
        assertThat(SqlTrace.statements).hasSize(2).allMatch(sql -> sql.contains("skip locked"));
        // Оба экземпляра остановились между commit подбора и сетевым вызовом.
        when(clock.instant()).thenReturn(FIRST_RETRY.plusSeconds(74));
        job.recover();
        verifyNoInteractions(challenge);
        when(clock.instant()).thenReturn(FIRST_RETRY.plusSeconds(75));
        List<SealedAttempt> retried = new ArrayList<>(transactions.claim(3));
        retried.addAll(transactions.claim(3));
        assertThat(retried).containsExactlyInAnyOrderElementsOf(expected);
        doReturn(success).when(challenge).beginProofUpload(request, null);
        service.authorize(retried.stream().filter(attempt::equals).findFirst().orElseThrow(), null);
        assertThat(submissions()).isOne();
        verify(challenge).beginProofUpload(request, null);
    }

    @Test
    void checksUploadDeadlineAfterWaitingForLock(@Autowired AttemptLock lock) throws Exception {
        doReturn(success).when(challenge).beginProofUpload(request, null);
        when(clock.instant()).thenReturn(UPLOAD_DEADLINE.minusMillis(1));
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<AuthorizationResult> result = lock.waitUntilDeadline(pool, () -> service.authorize(attempt, null),
                attempt.attemptId());
            assertThat(result.get(10, TimeUnit.SECONDS).submissionStatus()).isEqualTo("VERIFYING");
        }
        assertThat(jdbc.queryForObject("select state from video_submissions", String.class)).isEqualTo("VERIFYING");
    }

    /** Переводит часы ровно на дедлайн после начала ожидания блокировки другим соединением. */
    @TestComponent
    @RequiredArgsConstructor
    static class AttemptLock {
        private final JdbcTemplate jdbc;
        private final Clock clock;

        @Transactional
        public Future<AuthorizationResult> waitUntilDeadline(ExecutorService pool, Callable<AuthorizationResult> action,
                                                           UUID attemptId) {
            jdbc.queryForObject("select id from video_capture_attempts where id=? for update", UUID.class, attemptId);
            Future<AuthorizationResult> result = pool.submit(action);
            await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() -> jdbc.queryForObject("""
                select exists(select from pg_locks where locktype='transactionid' and not granted
                              and pg_backend_pid() = any(pg_blocking_pids(pid)))
                """, Boolean.class));
            when(clock.instant()).thenReturn(UPLOAD_DEADLINE);
            return result;
        }
    }

    private int submissions() {
        return jdbc.queryForObject("select count(*) from video_submissions", Integer.class);
    }
}
