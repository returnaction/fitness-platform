package io.github.returnaction.fitness.videoproof.processing.service;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.pendingJob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.messaging.ProcessingListener;
import io.github.returnaction.fitness.videoproof.processing.messaging.ProcessingPublisher;
import io.github.returnaction.fitness.videoproof.processing.scheduler.ProcessingScheduler;
import io.github.returnaction.fitness.videoproof.processing.storage.ProcessingCredentials;
import io.github.returnaction.fitness.videoproof.processing.workspace.ProcessingWorkspace;
import io.github.returnaction.fitness.videoproof.review.service.ReviewOutbox;
import io.github.returnaction.fitness.videoproof.upload.storage.S3UploadSigner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = {TaskScheduler.class, ChallengeAccessClient.class})
@Import(ProcessingJobTransactionsTest.ConcurrentJob.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest
class ProcessingJobTransactionsTest {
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
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", SqlCounter.class::getName);
    }

    /** Считает SQL Hibernate без команд подготовки данных через JdbcTemplate. */
    public static class SqlCounter implements StatementInspector {
        static final AtomicInteger statements = new AtomicInteger();

        @Override
        public String inspect(String sql) {
            statements.incrementAndGet();
            return sql;
        }
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ProcessingJobTransactions transactions;
    @Autowired
    private ConcurrentJob concurrentJob;
    @Autowired
    private ProcessingSourceReader processingSourceReader;

    @BeforeEach
    void clearJobs() {
        jdbc.execute("truncate table trusted_capture_devices, video_proof_outbox cascade");
    }

    @Test
    void waitsForWorkspaceAndBothKeysWithoutSpendingAttempts(@TempDir Path root) throws IOException {
        UUID job = pendingJob(jdbc);
        Path access = root.resolve("access");
        Path secret = root.resolve("secret");
        ProcessingProperties properties = new ProcessingProperties(root.toString(), Duration.ofSeconds(5),
            Duration.ofSeconds(30), Duration.ofMinutes(15), access.toString(), secret.toString());
        SimpleMessageListenerContainer container = mock(SimpleMessageListenerContainer.class);
        ProcessingPublisher publisher = mock(ProcessingPublisher.class);
        ProcessingWorker worker = mock(ProcessingWorker.class);
        ProcessingListener listener = new ProcessingListener(transactions, worker,
            new ProcessingWorkspace(properties, Clock.systemUTC()), new ProcessingCredentials(properties), container);
        ProcessingScheduler scheduler = new ProcessingScheduler(transactions, publisher, worker, listener);

        Files.createDirectory(root.resolve("in"));
        Files.createDirectory(root.resolve("out"));
        scheduler.recover();
        scheduler.dispatch();
        Files.writeString(access, "test-access");
        Files.writeString(secret, "  ");
        scheduler.recover();
        scheduler.dispatch();
        verifyNoInteractions(container, publisher);
        assertThat(jdbc.queryForObject("""
            select state = 'PENDING' and attempt_count = 0 and next_dispatch_at = created_at
              from video_processing_jobs where id = ?
            """, Boolean.class, job)).isTrue();

        Files.writeString(secret, "test-secret");
        Files.delete(root.resolve("out"));
        scheduler.recover();
        scheduler.dispatch();
        verifyNoInteractions(container, publisher);

        Files.createDirectory(root.resolve("out"));
        scheduler.recover();
        scheduler.dispatch();
        verify(container).start();
        verify(publisher).publish(job);
        assertThat(transactions.claim(job).orElseThrow().attemptCount()).isOne();
    }

    @Test
    void redispatchesOldestDueJobAfterSixtySecondsWithoutSpendingAttempts() {
        UUID newer = pendingJob(jdbc);
        UUID older = pendingJob(jdbc);
        jdbc.update("update video_processing_jobs set next_dispatch_at = now() - interval '1 minute' where id = ?", older);

        assertThat(transactions.reserveDispatch()).contains(older);
        assertThat(transactions.reserveDispatch()).contains(newer);
        assertThat(transactions.reserveDispatch()).isEmpty();
        assertThat(jdbc.queryForObject("""
            select count(*) from video_processing_jobs
             where next_dispatch_at = updated_at + interval '60 seconds'
               and state = 'PENDING' and attempt_count = 0
            """, Integer.class)).isEqualTo(2);

        jdbc.update("update video_processing_jobs set next_dispatch_at = now() where id = ?", older);
        assertThat(transactions.reserveDispatch()).contains(older);
        ProcessingClaim claim = transactions.claim(older).orElseThrow();
        assertThat(claim.attemptCount()).isOne();
        assertThat(claim.reconciling()).isFalse();
        Instant started = jdbc.queryForObject("select updated_at from video_processing_jobs where id = ?",
            Timestamp.class, older).toInstant();
        assertThat(claim.leaseUntil()).isEqualTo(started.plus(Duration.ofMinutes(15)));
    }

    @Test
    void skipsLockedDispatchAndSerializesConcurrentDeliveries() throws Exception {
        UUID locked = pendingJob(jdbc);
        UUID available = pendingJob(jdbc);
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<Optional<ProcessingClaim>> duplicate = concurrentJob.claimFirst(locked, available, worker);
            assertThat(duplicate.get(5, TimeUnit.SECONDS)).isEmpty();
        }
        assertThat(jdbc.queryForObject("select attempt_count from video_processing_jobs where id = ?",
            Integer.class, locked)).isOne();
        assertThat(transactions.reserveDispatch()).isEmpty();
    }

    @Test
    void checksRetryTimeAfterWaitingForCommit() throws Exception {
        UUID job = pendingJob(jdbc);
        transactions.claim(job).orElseThrow();
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<Optional<ProcessingClaim>> waiting = concurrentJob.completeBeforeDelivery(job, worker);
            assertThat(waiting.get(5, TimeUnit.SECONDS).orElseThrow().attemptCount()).isEqualTo(2);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"RETRY_WAIT", "RECONCILING"})
    void ignoresEarlyDuplicatesAndOnlyReconcilesAfterFifthAttempt(String state) {
        UUID job = pendingJob(jdbc);
        boolean last = state.equals("RECONCILING");
        jdbc.update("""
            update video_processing_jobs set state = ?, attempt_count = ?, last_error_code = 'TIMEOUT',
                   next_attempt_at = now() + interval '1 hour', next_dispatch_at = now() + interval '1 hour'
             where id = ?
            """, state, last ? 5 : 4, job);
        assertThat(transactions.reserveDispatch()).isEmpty();
        assertThat(transactions.claim(job)).isEmpty();

        jdbc.update("update video_processing_jobs set next_attempt_at = now(), next_dispatch_at = now() where id = ?", job);
        assertThat(transactions.reserveDispatch()).contains(job);
        ProcessingClaim claim = transactions.claim(job).orElseThrow();
        assertThat(claim.attemptCount()).isEqualTo(5);
        assertThat(claim.reconciling()).isEqualTo(last);
        assertThat(jdbc.queryForObject("select state from video_processing_jobs where id = ?", String.class, job))
            .isEqualTo(last ? "RECONCILING" : "RUNNING");
    }

    @Test
    void listsOnlyExpiredOwnersWithoutReleasingThemOrClaimingFinalJobs() {
        UUID expired = pendingJob(jdbc);
        transactions.claim(expired).orElseThrow();
        transactions.claim(pendingJob(jdbc)).orElseThrow();
        Instant deadline = jdbc.queryForObject("""
            update video_processing_jobs set lease_until = now() where id = ? returning lease_until
            """, Timestamp.class, expired).toInstant();
        assertThat(transactions.expired()).containsExactly(new ProcessingClaim(expired, 1, deadline));
        assertThat(transactions.claim(expired)).isEmpty();
        assertThat(transactions.reserveDispatch()).isEmpty();
        assertThat(transactions.expired()).containsExactly(new ProcessingClaim(expired, 1, deadline));

        jdbc.update("""
            update video_processing_jobs set state = 'BLOCKED', lease_until = null, last_error_code = 'INVALID_MEDIA'
             where id = ?
            """, expired);
        assertThat(transactions.claim(expired)).isEmpty();
        assertThat(transactions.expired()).isEmpty();
        assertThatThrownBy(() -> transactions.claim(UUID.randomUUID())).isInstanceOf(NoSuchElementException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 16})
    void loadsManifestAndOrderedVersionsInTwoStatements(int count) {
        UUID job = pendingJob(jdbc);
        ProcessingSource source = confirmed(job, count);
        confirmed(pendingJob(jdbc), 2);
        SqlCounter.statements.set(0);
        assertThat(processingSourceReader.read(job)).isEqualTo(source);
        assertThat(SqlCounter.statements.get()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "update video_capture_attempts set signed_manifest = 'invalid'",
        "update video_parts set bucket = 'another'",
        "update video_parts set object_key = 'v1/submissions/another/init.mp4' where part_number = -1",
        "delete from video_parts where part_number = 0",
        "delete from capture_commitments where part_number = 1",
        "update video_parts set size_bytes = size_bytes + 1",
        "update video_parts set sha256 = sha256('wrong')",
        "update capture_commitments set duration_ms = duration_ms + 1 where part_number = 0",
        "update capture_commitments set commitment_hash = sha256('wrong') where part_number = 1"
    })
    void refusesInconsistentManifestOrVersions(String corruption) {
        UUID job = pendingJob(jdbc);
        confirmed(job, 2);
        jdbc.execute(corruption);
        assertThatThrownBy(() -> processingSourceReader.read(job))
            .isInstanceOf(ProcessingFailure.class).hasMessage("INTEGRITY_FAILED");
    }

    private ProcessingSource confirmed(UUID job, int count) {
        UUID submission = ProcessingFixtures.submissionId(jdbc, job);
        List<ProcessingSource.Part> parts = new ArrayList<>();
        for (int i = -1; i < count; i++) {
            parts.add(new ProcessingSource.Part(S3UploadSigner.objectKey(submission, i),
                "version-" + i, 1024 + i, "%064x".formatted(i + 1)));
        }
        ProcessingSource source = new ProcessingSource(submission, count * 10000L, parts);
        ProcessingFixtures.confirmParts(jdbc, job, source);
        return source;
    }

    @Test
    void checksDeadlineAfterLockAndIgnoresStaleResultsOnNextAttempt() throws Exception {
        UUID job = pendingJob(jdbc);
        ProcessingClaim first = transactions.claim(job).orElseThrow();
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            concurrentJob.expireBeforeSuccess(first, worker).get(5, TimeUnit.SECONDS);
        }
        assertOutcome(job, "RETRY_WAIT", "TIMEOUT", 1);
        assertThat(jdbc.queryForObject("select count(*) from video_assets", Integer.class)).isZero();
        ProcessingClaim second = nextClaim(job);
        transactions.succeed(first, asset(job, 1));
        transactions.fail(first, ProcessingError.NO_SPACE, false);
        transactions.succeed(second, asset(job, 2));
        transactions.succeed(second, asset(job, 1));
        transactions.fail(second, ProcessingError.NO_SPACE, false);
        assertOutcome(job, "SUCCEEDED", null, 2);
        assertThat(jdbc.queryForList("select object_version from video_assets", String.class))
            .containsExactly("version-2");
        assertThat(jdbc.queryForObject("""
            select count(*) from video_proof_outbox o
              join video_assets a on a.submission_id = o.aggregate_id
              join video_submissions s on s.id = o.aggregate_id
             where o.submission_id = s.id and o.generation = 1 and o.event_type = 'video.ready'
               and o.created_at = a.created_at and o.published_at is null
               and o.payload = jsonb_build_object('submissionId', s.id, 'authorizationId', s.authorization_id,
                   'taskId', s.task_id, 'assetId', a.id, 'assetGeneration', 1)
            """, Integer.class)).isOne();
    }

    @Test
    void concurrentDiscoveryKeepsOneEventEvenAfterAcknowledgement(@Autowired ReviewOutbox reviewOutbox)
            throws Exception {
        UUID job = pendingJob(jdbc);
        transactions.succeed(transactions.claim(job).orElseThrow(), asset(job, 1));
        // Состояние после обновления с 031 до первого запуска обработчика 032.
        jdbc.execute("truncate video_proof_outbox");
        try (ExecutorService worker = Executors.newSingleThreadExecutor()) {
            concurrentJob.discoverBeforeCommit(worker).get(5, TimeUnit.SECONDS);
        }
        UUID eventId = jdbc.queryForObject("select event_id from video_proof_outbox", UUID.class);
        reviewOutbox.acknowledge(List.of(eventId));
        reviewOutbox.backfill();
        assertThat(jdbc.queryForList("select event_id from video_proof_outbox", UUID.class)).containsExactly(eventId);
        assertThat(reviewOutbox.pending(null, 10)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"video_assets", "video_proof_outbox"})
    void rollsBackSuccessIfTheAssetOrOutboxInsertFails(String table) {
        UUID job = pendingJob(jdbc);
        ProcessingClaim claim = transactions.claim(job).orElseThrow();
        jdbc.execute("""
            create or replace function skip_asset() returns trigger language plpgsql as
            $$ begin return null; end $$
            """);
        jdbc.execute("create trigger skip_asset before insert on " + table + " for each row execute function skip_asset()");
        try {
            assertThatThrownBy(() -> transactions.succeed(claim, asset(job, 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertOutcome(job, "RUNNING", null, 1);
            assertThat(jdbc.queryForObject("select count(*) from video_assets", Integer.class)).isZero();
        } finally {
            jdbc.execute("drop trigger skip_asset on " + table);
            jdbc.execute("drop function skip_asset()");
        }
        transactions.succeed(claim, asset(job, 1));
        assertOutcome(job, "SUCCEEDED", null, 1);
    }

    @ParameterizedTest
    @EnumSource(value = ProcessingError.class, names = {"INVALID_MEDIA", "NO_SPACE", "INTEGRITY_FAILED"})
    void blocksProvenDamageOrStorageExhaustion(ProcessingError error) {
        UUID job = pendingJob(jdbc);
        transactions.fail(transactions.claim(job).orElseThrow(), error, false);
        assertOutcome(job, "BLOCKED", error.name(), 1);
        assertThat(transactions.claim(job)).isEmpty();
        assertThat(transactions.reserveDispatch()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void lateNoSpaceCancelsWaitingStep(int number) {
        UUID job = pendingJob(jdbc);
        ProcessingClaim claim = number == 1 ? transactions.claim(job).orElseThrow() : fifthClaim(job);
        jdbc.update("update video_processing_jobs set lease_until = now() where id = ?", job);
        transactions.fail(transactions.expired().getFirst(), ProcessingError.TIMEOUT, true);
        assertOutcome(job, number == 1 ? "RETRY_WAIT" : "RECONCILING", "TIMEOUT", number);
        transactions.fail(claim, ProcessingError.NO_SPACE, false);
        assertOutcome(job, "BLOCKED", "NO_SPACE", number);
    }

    @Test
    void knownFailureOnFifthAttemptDoesNotReconcile() {
        UUID job = pendingJob(jdbc);
        transactions.fail(fifthClaim(job), ProcessingError.S3_UNAVAILABLE, false);
        assertOutcome(job, "BLOCKED", "S3_UNAVAILABLE", 5);
        assertThat(transactions.claim(job)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlyReconcilesUncertainFifthAttempt(boolean found) {
        UUID job = pendingJob(jdbc);
        ProcessingClaim fifth = fifthClaim(job);
        transactions.fail(fifth, ProcessingError.S3_UNAVAILABLE, true);
        transactions.succeed(fifth, asset(job, 5));
        assertOutcome(job, "RECONCILING", "S3_UNAVAILABLE", 5);
        assertDelay(job, 15);
        ProcessingClaim reconciliation = nextClaim(job);
        assertThat(reconciliation.reconciling()).isTrue();
        if (found) {
            transactions.succeed(reconciliation, asset(job, 4));
            assertOutcome(job, "SUCCEEDED", null, 5);
            assertThat(jdbc.queryForList("select object_version from video_assets", String.class))
                .containsExactly("version-4");
        } else {
            transactions.fail(reconciliation, ProcessingError.S3_UNAVAILABLE, true);
            transactions.succeed(reconciliation, asset(job, 5));
            assertOutcome(job, "BLOCKED", "RECOVERY_UNCONFIRMED", 5);
            assertThat(jdbc.queryForObject("select count(*) from video_assets", Integer.class)).isZero();
        }
        assertThat(transactions.claim(job)).isEmpty();
    }

    private ProcessingClaim fifthClaim(UUID job) {
        ProcessingClaim claim = transactions.claim(job).orElseThrow();
        for (int minutes : List.of(1, 2, 4, 8)) {
            transactions.fail(claim, ProcessingError.WORKER_UNAVAILABLE, false);
            assertOutcome(job, "RETRY_WAIT", "WORKER_UNAVAILABLE", claim.attemptCount());
            assertDelay(job, minutes);
            claim = nextClaim(job);
        }
        return claim;
    }

    private ProcessingClaim nextClaim(UUID job) {
        jdbc.update("update video_processing_jobs set next_attempt_at = now(), next_dispatch_at = now() where id = ?", job);
        return transactions.claim(job).orElseThrow();
    }

    private void assertDelay(UUID job, int minutes) {
        assertThat(transactions.claim(job)).isEmpty();
        assertThat(jdbc.queryForObject("""
            select next_attempt_at = updated_at + ? * interval '1 minute' and next_dispatch_at = next_attempt_at
              from video_processing_jobs where id = ?
            """, Boolean.class, minutes, job)).isTrue();
    }

    private void assertOutcome(UUID job, String state, String error, int attempt) {
        assertThat(jdbc.queryForObject("""
            select state = ? and last_error_code is not distinct from ? and attempt_count = ?
              from video_processing_jobs where id = ?
            """, Boolean.class, state, error, attempt, job)).isTrue();
    }

    private static PlaybackAsset asset(UUID job, int number) {
        return new PlaybackAsset("v1/playback/" + job + "/" + number + ".mp4",
            "version-" + number, 1000, "ab".repeat(32), 3000);
    }

    /** Второе соединение достигает реальной блокировки PostgreSQL до завершения первой транзакции. */
    @TestComponent
    @RequiredArgsConstructor
    static class ConcurrentJob {
        private final JdbcTemplate jdbc;
        private final ProcessingJobTransactions transactions;
        private final ReviewOutbox reviewOutbox;

        /** Первый INSERT не зафиксирован, когда второй сервер пытается обнаружить тот же готовый MP4. */
        @Transactional
        public Future<?> discoverBeforeCommit(ExecutorService worker) {
            reviewOutbox.backfill();
            Future<?> result = worker.submit(reviewOutbox::backfill);
            waitForLock();
            return result;
        }

        @Transactional
        public Future<Optional<ProcessingClaim>> claimFirst(UUID locked, UUID available, ExecutorService worker)
                throws Exception {
            lock(locked);
            assertThat(worker.submit(transactions::reserveDispatch).get(5, TimeUnit.SECONDS)).contains(available);
            Future<Optional<ProcessingClaim>> duplicate = startWaitingClaim(locked, worker);
            assertThat(transactions.claim(locked)).isPresent();
            return duplicate;
        }

        @Transactional
        public Future<Optional<ProcessingClaim>> completeBeforeDelivery(UUID job, ExecutorService worker) {
            lock(job);
            Future<Optional<ProcessingClaim>> waiting = startWaitingClaim(job, worker);
            // Срок наступает после начала второй транзакции, но до получения ею блокировки.
            jdbc.update("""
                update video_processing_jobs set state = 'RETRY_WAIT', lease_until = null, last_error_code = 'TIMEOUT',
                       next_attempt_at = statement_timestamp(), next_dispatch_at = statement_timestamp()
                 where id = ?
                """, job);
            return waiting;
        }

        private void lock(UUID id) {
            jdbc.queryForObject("select id from video_processing_jobs where id = ? for update", UUID.class, id);
        }

        private Future<Optional<ProcessingClaim>> startWaitingClaim(UUID job, ExecutorService worker) {
            Future<Optional<ProcessingClaim>> result = worker.submit(() -> transactions.claim(job));
            waitForLock();
            return result;
        }

        @Transactional
        public Future<?> expireBeforeSuccess(ProcessingClaim claim, ExecutorService worker) {
            lock(claim.jobId());
            Future<?> result = worker.submit(() -> transactions.succeed(claim, asset(claim.jobId(), 1)));
            waitForLock();
            jdbc.update("update video_processing_jobs set lease_until = statement_timestamp() where id = ?", claim.jobId());
            return result;
        }

        private void waitForLock() {
            await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() -> jdbc.queryForObject("""
                select exists(select from pg_locks where locktype = 'transactionid' and not granted
                              and pg_backend_pid() = any(pg_blocking_pids(pid)))
                """, Boolean.class));
        }
    }
}
