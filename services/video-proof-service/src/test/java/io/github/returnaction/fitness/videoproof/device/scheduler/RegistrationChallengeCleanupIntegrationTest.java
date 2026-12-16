package io.github.returnaction.fitness.videoproof.device.scheduler;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationRateLimiter;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeService;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет очистку в отдельных транзакциях на общей PostgreSQL. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(properties = {
    "video-proof.device-registration.cleanup-batch-size=2",
    "video-proof.device-registration.cleanup-interval=17m",
    "spring.datasource.hikari.connection-init-sql=set lock_timeout = '3s'"
})
class RegistrationChallengeCleanupIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-14T13:00:00Z");
    private static final Instant CUTOFF = NOW.minus(Duration.ofHours(24));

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
    }

    @MockitoBean
    private ChallengeAccessClient challengeAccessClient;
    @MockitoBean
    private Clock clock;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    @Autowired
    private DeviceRegistrationProperties deviceRegistrationProperties;
    @Autowired
    private RegistrationChallengeService registrationChallengeService;
    @Autowired
    private RegistrationChallengeCleanupJob registrationChallengeCleanupJob;

    private final UUID userId = randomUUID();
    private final UUID lockedKey = randomUUID();

    @Test
    void passesConfiguredRetentionAndBatchSizeToRepository() {
        DeviceRegistrationChallengeRepository batchRepo = mock(DeviceRegistrationChallengeRepository.class);
        DeviceRegistrationProperties settings = new DeviceRegistrationProperties(
            Duration.ofMinutes(5), 10, 10, Duration.ofHours(3), Duration.ofMinutes(17), 2);
        when(clock.instant()).thenReturn(NOW);
        new RegistrationChallengeCleanupJob(batchRepo, settings, clock).deleteExpiredChallenges();
        verify(batchRepo).deleteExpiredBatch(NOW.minus(Duration.ofHours(3)), 2);
    }

    @Test
    void schedulesCleanupWithConfiguredDelay(@Autowired ScheduledTaskHolder tasks) {
        String cleanupMethod = RegistrationChallengeCleanupJob.class.getName() + ".deleteExpiredChallenges";
        assertDelay(tasks, cleanupMethod, Duration.ofMinutes(17));
        assertDelay(tasks, DeviceRegistrationRateLimiter.class.getName() + ".removeExpiredWindows", Duration.ofMinutes(1));
    }

    private void assertDelay(ScheduledTaskHolder tasks, String cleanupMethod, Duration interval) {
        assertThat(tasks.getScheduledTasks())
            .filteredOn(scheduled -> cleanupMethod.equals(scheduled.toString()))
            .singleElement().satisfies(scheduled -> {
                FixedDelayTask task = (FixedDelayTask) scheduled.getTask();
                assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ZERO);
                assertThat(task.getIntervalDuration()).isEqualTo(interval);
            });
    }

    @Test
    void deletesConsumedAndUnusedChallengesAtRetentionBoundaryAndAllowsFreshIssue() {
        when(clock.instant()).thenReturn(NOW);
        UUID device = randomUUID();
        UUID consumed = randomUUID();
        UUID reusable = randomUUID();
        UUID recent = randomUUID();
        UUID active = randomUUID();
        insertChallenge(consumed, CUTOFF.minusSeconds(1));
        insertChallenge(reusable, CUTOFF);
        insertChallenge(recent, CUTOFF.plusNanos(1_000));
        insertChallenge(active, NOW.plusSeconds(60));
        jdbcTemplate.update("""
            insert into trusted_capture_devices
                (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
            values (?, ?, 'test', sha256(uuid_send(?)), 'ACTIVE', 'LOCAL', ?::timestamptz)
            """, device, userId, device, CUTOFF.minusSeconds(60).toString());
        jdbcTemplate.update("""
            update device_registration_challenges set consumed_at = expires_at - interval '59 seconds', device_id = ?
             where user_id = ? and idempotency_key = ?
            """, device, userId, consumed);

        registrationChallengeCleanupJob.deleteExpiredChallenges();

        assertThat(jdbcTemplate.queryForList("select idempotency_key from device_registration_challenges where user_id = ?",
            UUID.class, userId)).containsExactlyInAnyOrder(recent, active);
        assertThat(jdbcTemplate.queryForObject("select status from trusted_capture_devices where id = ?", String.class, device))
            .isEqualTo("ACTIVE");
        assertThat(registrationChallengeService.issue(userId, reusable).created()).isTrue();
    }

    /** До блокировки готовим строки, видимые обоим планировщикам. */
    @BeforeTransaction
    void prepareBatches() {
        jdbcTemplate.execute("truncate device_registration_challenges");
        for (int i = 0; i < 11; i++) {
            insertChallenge(randomUUID(), CUTOFF);
        }
        assertThat(deviceRegistrationChallengeRepo.deleteExpiredBatch(CUTOFF, 2)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("select count(*) from device_registration_challenges", Long.class)).isEqualTo(9);
        insertChallenge(lockedKey, CUTOFF.minusSeconds(10));
    }

    @Test
    @Transactional
    void concurrentJobsSkipLockedRowAndDrainRemainingBatches() throws Exception {
        jdbcTemplate.queryForObject("select id from device_registration_challenges where idempotency_key = ? for update",
            UUID.class, lockedKey);
        CyclicBarrier start = new CyclicBarrier(2);
        when(clock.instant()).thenAnswer(invocation -> {
            start.await(5, SECONDS);
            return NOW;
        });
        RegistrationChallengeCleanupJob second = new RegistrationChallengeCleanupJob(
            deviceRegistrationChallengeRepo, deviceRegistrationProperties, clock);
        try (ExecutorService workers = Executors.newFixedThreadPool(2)) {
            Future<?> firstRun = workers.submit(registrationChallengeCleanupJob::deleteExpiredChallenges);
            Future<?> secondRun = workers.submit(second::deleteExpiredChallenges);
            firstRun.get(10, SECONDS);
            secondRun.get(10, SECONDS);
        }
        assertThat(jdbcTemplate.queryForList("select idempotency_key from device_registration_challenges", UUID.class))
            .containsExactly(lockedKey);
    }

    private void insertChallenge(UUID key, Instant expiresAt) {
        jdbcTemplate.update("""
            insert into device_registration_challenges
                (id, user_id, idempotency_key, challenge, created_at, expires_at)
            values (gen_random_uuid(), ?, ?, sha256(uuid_send(gen_random_uuid())), ?::timestamptz, ?::timestamptz)
            """, userId, key, expiresAt.minusSeconds(300).toString(), expiresAt.toString());
    }
}
