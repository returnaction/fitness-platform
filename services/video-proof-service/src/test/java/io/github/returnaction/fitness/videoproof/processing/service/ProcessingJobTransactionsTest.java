package io.github.returnaction.fitness.videoproof.processing.service;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.pendingJob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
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
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ProcessingJobTransactions transactions;
    @Autowired
    private ConcurrentJob concurrentJob;

    @BeforeEach
    void clearJobs() {
        jdbc.execute("truncate table trusted_capture_devices cascade");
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

    /** Второе соединение достигает реальной блокировки PostgreSQL до завершения первой транзакции. */
    @TestComponent
    @RequiredArgsConstructor
    static class ConcurrentJob {
        private final JdbcTemplate jdbc;
        private final ProcessingJobTransactions transactions;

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
            await().pollInSameThread().atMost(Duration.ofSeconds(8)).until(() -> jdbc.queryForObject("""
                select exists(select from pg_locks where locktype = 'transactionid' and not granted
                              and pg_backend_pid() = any(pg_blocking_pids(pid)))
                """, Boolean.class));
            return result;
        }
    }
}
