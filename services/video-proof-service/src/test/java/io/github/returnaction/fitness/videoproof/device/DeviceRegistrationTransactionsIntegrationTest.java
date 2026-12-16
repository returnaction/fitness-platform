package io.github.returnaction.fitness.videoproof.device;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.device.DeviceRegistrationIntegrationTest.SqlTrace;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.exception.DeviceRegistrationConflictException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.scheduler.RegistrationChallengeCleanupJob;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.VerifiedDeviceKey;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationResult;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeService;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationTransactions;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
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

/** Проверяет сохранение после аттестации на отдельных соединениях с реальными блокировками и commit. */
@Testcontainers
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest
@ActiveProfiles("test")
@MockitoBean(types = {TaskScheduler.class, ChallengeAccessClient.class})
@Import(DeviceRegistrationTransactionsIntegrationTest.ConcurrentRegistration.class)
class DeviceRegistrationTransactionsIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-14T12:00:00Z");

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

    @Autowired
    private DeviceRegistrationTransactions deviceRegistrationTransactions;
    @Autowired
    private RegistrationChallengeService registrationChallengeService;
    @Autowired
    private DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    @Autowired
    private RegistrationChallengeCleanupJob registrationChallengeCleanupJob;
    @Autowired
    private ConcurrentRegistration concurrentRegistration;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @MockitoBean
    private Clock clock;

    private final UUID user = randomUUID();
    private final UUID issuanceKey = randomUUID();
    private UUID id;
    private Instant expiresAt;
    private byte[] challenge;
    private VerifiedDeviceKey key;

    @BeforeEach
    void issueAndRead() throws GeneralSecurityException {
        when(clock.instant()).thenReturn(NOW);
        RegistrationChallengeResponse issued = registrationChallengeService.issue(user, issuanceKey)
            .response();
        id = issued.registrationChallengeId();
        expiresAt = issued.expiresAt();
        challenge = read(id, user);
        key = newKey();
        SqlTrace.statements.clear();
    }

    private byte[] read(UUID challengeId, UUID userId) {
        return deviceRegistrationChallengeRepo.findForRegistration(challengeId, userId).orElseThrow().getChallenge();
    }

    private static VerifiedDeviceKey newKey() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        byte[] spki = generator.generateKeyPair().getPublic().getEncoded();
        return new VerifiedDeviceKey(spki, MessageDigest.getInstance("SHA-256").digest(spki), AttestationMode.STRICT);
    }

    private DeviceRegistrationResult register() {
        return deviceRegistrationTransactions.register(user, id, challenge, key);
    }

    @Test
    void waitForWinnerThenReplayWithoutSecondInsert() throws Exception {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<DeviceRegistrationResult> pending = concurrentRegistration.registerAndQueue(this::register,
                this::register, executor);
            DeviceRegistrationResult replay = pending.get(5, SECONDS);
            assertThat(replay.created()).isFalse();
            assertThat(replay.response().deviceId()).isEqualTo(deviceId(id));
            assertThat(replay.response().registeredAt()).isEqualTo(NOW);
            assertThat(deviceCount(user)).isOne();
            assertThat(SqlTrace.statements).satisfiesExactly(
                sql -> assertThat(sql).contains("for update"),
                sql -> assertThat(sql).startsWith("insert into trusted_capture_devices"),
                sql -> assertThat(sql).contains("for update"),
                sql -> assertThat(sql).startsWith("update device_registration_challenges"),
                sql -> assertThat(sql).startsWith("select").contains("trusted_capture_devices"));
        }
    }

    @Test
    void differentKeyLosesAfterWaitingForSameChallenge() throws Exception {
        VerifiedDeviceKey other = newKey();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<DeviceRegistrationResult> pending = concurrentRegistration.registerAndQueue(this::register,
                () -> deviceRegistrationTransactions.register(user, id, challenge, other), executor);
            assertThatThrownBy(() -> pending.get(5, SECONDS)).hasCauseInstanceOf(RegistrationChallengeConsumedException.class);
            assertThat(deviceCount(user)).isOne();
            assertThat(deviceId(id)).isNotNull();
        }
    }

    @Test
    void sameFingerprintOnOtherChallengeWaitsForUniqueIndexAndLeavesSecondIssueUnused() throws Exception {
        UUID other = registrationChallengeService.issue(user, randomUUID()).response()
            .registrationChallengeId();
        byte[] second = read(other, user);
        SqlTrace.statements.clear();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<DeviceRegistrationResult> pending = concurrentRegistration.registerAndQueue(this::register,
                () -> deviceRegistrationTransactions.register(user, other, second, key), executor);
            assertThatThrownBy(() -> pending.get(5, SECONDS)).hasCauseInstanceOf(DeviceRegistrationConflictException.class)
                .cause().extracting("code").isEqualTo("device_key_already_registered");
            assertThat(deviceCount(user)).isOne();
            assertThat(deviceId(id)).isNotNull();
            assertThat(deviceId(other)).isNull();
            assertThat(SqlTrace.statements).satisfiesExactly(
                sql -> assertThat(sql).contains("for update"),
                sql -> assertThat(sql).startsWith("insert"),
                sql -> assertThat(sql).contains("for update"),
                sql -> assertThat(sql).contains("on conflict on constraint trusted_capture_devices_fingerprint_uk"),
                sql -> assertThat(sql).startsWith("update device_registration_challenges"));
        }
    }

    @Test
    void concurrentIssuanceObservesActualRegistrationCommit() throws Exception {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> pending = concurrentRegistration.registerAndQueue(this::register,
                () -> registrationChallengeService.issue(user, issuanceKey), executor);
            assertThatThrownBy(() -> pending.get(5, SECONDS)).hasCauseInstanceOf(RegistrationChallengeConsumedException.class);
            assertThat(deviceId(id)).isNotNull();
        }
    }

    @Test
    void anotherPlayerCompletesBeforeFirstTransactionCommits() throws Exception {
        UUID player = randomUUID();
        UUID other = registrationChallengeService.issue(player, randomUUID()).response()
            .registrationChallengeId();
        byte[] second = read(other, player);
        VerifiedDeviceKey phone = newKey();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            concurrentRegistration.registerIndependently(this::register,
                () -> deviceRegistrationTransactions.register(player, other, second, phone), executor);
            assertThat(deviceCount(user)).isOne();
            assertThat(deviceCount(player)).isOne();
            assertThat(deviceId(id)).isNotNull().isNotEqualTo(deviceId(other));
            assertThat(deviceId(other)).isNotNull();
            assertThat(jdbcTemplate.queryForObject("""
                select count(*) from device_registration_challenges c
                  join trusted_capture_devices d on d.id = c.device_id and d.user_id = c.user_id
                 where (c.id = ? and c.user_id = ?) or (c.id = ? and c.user_id = ?)
                """, Integer.class, id, user, other, player)).isEqualTo(2);
        }
    }

    @Test
    void deadlineReachedDuringLockWait() throws Exception {
        when(clock.instant()).thenReturn(expiresAt.minusMillis(1));
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<DeviceRegistrationResult> pending = concurrentRegistration.holdUntilExpiry(id, expiresAt,
                this::register, executor);
            assertThatThrownBy(() -> pending.get(5, SECONDS)).hasCauseInstanceOf(RegistrationChallengeExpiredException.class);
            assertThat(deviceCount(user)).isZero();
            assertThat(deviceId(id)).isNull();
        }
    }

    @Test
    void cleanupBetweenReadAndLockLeavesNoDevice() {
        when(clock.instant()).thenReturn(expiresAt.plus(Duration.ofHours(24)));
        registrationChallengeCleanupJob.deleteExpiredChallenges();
        assertThatThrownBy(this::register).isInstanceOf(RegistrationChallengeNotFoundException.class);
        assertThat(deviceCount(user)).isZero();
        assertThat(deviceRegistrationChallengeRepo.findForRegistration(id, user)).isEmpty();
    }

    @Test
    void lockRequiresBothOriginalChallengeAndOwner() {
        assertThatThrownBy(() -> deviceRegistrationTransactions.register(randomUUID(), id, challenge, key))
            .isInstanceOf(RegistrationChallengeNotFoundException.class);
        challenge[0] ^= 1;
        assertThatThrownBy(this::register).isInstanceOf(RegistrationChallengeNotFoundException.class);
        assertThat(deviceCount(user)).isZero();
        assertThat(deviceId(id)).isNull();
    }

    @Test
    void failureOnUpdateAtCommitRollsBackInsertAndAllowsRetry() {
        jdbcTemplate.execute("""
            create function reject_consumption() returns trigger language plpgsql as $$
            begin
                if exists (select from trusted_capture_devices where id = new.device_id) then
                    raise exception 'test rejection after device insert' using errcode = '23514';
                end if;
                return new;
            end $$
            """);
        try {
            jdbcTemplate.execute("""
                create trigger reject_consumption before update on device_registration_challenges
                for each row execute function reject_consumption()
                """);
            assertThatThrownBy(this::register).isInstanceOf(DataAccessException.class)
                .rootCause().hasMessageContaining("test rejection after device insert");
            assertThat(deviceCount(user)).isZero();
            assertThat(deviceId(id)).isNull();
        } finally {
            jdbcTemplate.execute("drop function reject_consumption() cascade");
        }
        DeviceRegistrationResult retry = register();
        assertThat(retry.created()).isTrue();
        assertThat(deviceId(id)).isEqualTo(retry.response().deviceId());
        assertThat(deviceCount(user)).isOne();
    }

    private UUID deviceId(UUID challengeId) {
        return jdbcTemplate.queryForObject("select device_id from device_registration_challenges where id = ?",
            UUID.class, challengeId);
    }

    private int deviceCount(UUID player) {
        return jdbcTemplate.queryForObject("select count(*) from trusted_capture_devices where user_id = ?",
            Integer.class, player);
    }

    /** Сохраняет транзакцию первого запроса открытой до наблюдаемого действия второго соединения. */
    @TestComponent
    @RequiredArgsConstructor
    static class ConcurrentRegistration {
        private final JdbcTemplate jdbcTemplate;
        private final Clock clock;

        @Transactional
        public <T> Future<T> registerAndQueue(Callable<DeviceRegistrationResult> first, Callable<T> second,
                                              ExecutorService executor) throws Exception {
            assertThat(first.call().created()).isTrue();
            Future<T> pending = executor.submit(second);
            awaitLock();
            return pending;
        }

        @Transactional
        public void registerIndependently(Callable<DeviceRegistrationResult> first,
                                          Callable<DeviceRegistrationResult> second,
                                          ExecutorService executor) throws Exception {
            assertThat(first.call().created()).isTrue();
            assertThat(executor.submit(second).get(5, SECONDS).created()).isTrue();
        }

        @Transactional
        public Future<DeviceRegistrationResult> holdUntilExpiry(UUID id, Instant expiresAt,
                                                                Callable<DeviceRegistrationResult> request,
                                                                ExecutorService executor) {
            jdbcTemplate.queryForObject("select id from device_registration_challenges where id = ? for update",
                UUID.class, id);
            Future<DeviceRegistrationResult> pending = executor.submit(request);
            awaitLock();
            when(clock.instant()).thenReturn(expiresAt);
            return pending;
        }

        private void awaitLock() {
            // pg_backend_pid() должен принадлежать соединению, удерживающему блокировку.
            await().pollInSameThread().atMost(Duration.ofSeconds(5)).until(() -> jdbcTemplate.queryForObject("""
                select exists(select from pg_locks where locktype = 'transactionid' and not granted
                              and pg_backend_pid() = any(pg_blocking_pids(pid)))
                """, Boolean.class));
        }
    }
}
