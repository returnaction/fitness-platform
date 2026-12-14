package io.github.returnaction.fitness.videoproof.device;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import io.github.returnaction.fitness.videoproof.device.security.RegistrationChallengeGenerator;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationService;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeResult;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lombok.RequiredArgsConstructor;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет выдачу, квоту и ожидание блокировок на независимых соединениях PostgreSQL. */
@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
@Import(DeviceRegistrationIntegrationTest.ConcurrentRequests.class)
public class DeviceRegistrationIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-14T12:00:00.123456Z");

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

    /** Сохраняет только SQL Hibernate без параметров. Данные фикстур создаются через JDBC. */
    public static class SqlTrace implements StatementInspector {
        public static final List<String> statements = new CopyOnWriteArrayList<>();

        @Override
        public String inspect(String sql) {
            statements.add(sql.stripLeading());
            return sql;
        }
    }

    @Autowired
    private DeviceRegistrationService deviceRegistrationService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ConcurrentRequests concurrentRequests;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private ChallengeAccessClient challengeAccessClient;
    @MockitoSpyBean
    private RegistrationChallengeGenerator registrationChallengeGenerator;
    @MockitoSpyBean
    private DeviceRegistrationProperties deviceRegistrationProperties;

    private final UUID user = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();

    @BeforeEach
    void setTime() {
        when(clock.instant()).thenReturn(NOW);
        SqlTrace.statements.clear();
    }

    @AfterEach
    void noExternalChecks() {
        verifyNoInteractions(challengeAccessClient);
    }

    @Test
    void sameBytesAndMicrosecondDeadlineAfterCommitWithoutAnotherGenerationOrWrite() {
        when(clock.instant()).thenReturn(NOW.plusNanos(999));
        RegistrationChallengeResult first = deviceRegistrationService.issueRegistrationChallenge(user, key);
        assertThat(first.created()).isTrue();
        assertThat(SqlTrace.statements).satisfiesExactly(
            sql -> assertThat(sql).contains("pg_advisory_xact_lock"),
            sql -> assertThat(sql).contains("for share"),
            sql -> assertThat(sql).contains("insert into device_registration_challenges"));
        RegistrationChallengeResponse response = first.response();
        assertThat(response.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(response.challenge()).matches("[a-zA-Z0-9_-]{43}");
        byte[] bytes = Base64.getUrlDecoder().decode(response.challenge());
        assertThat(bytes).hasSize(32);

        when(clock.instant()).thenReturn(response.expiresAt().minusNanos(1_000));
        SqlTrace.statements.clear();
        RegistrationChallengeResult replay = deviceRegistrationService.issueRegistrationChallenge(user, key);
        assertThat(replay.created()).isFalse();
        assertThat(replay.response()).isEqualTo(response);
        assertReadOnlyReplay();
        verify(registrationChallengeGenerator).generate();
        jdbcTemplate.queryForObject("""
            select challenge, created_at, expires_at from device_registration_challenges
             where id = ? and user_id = ? and idempotency_key = ?
            """, (rs, row) -> {
                assertThat(rs.getBytes(1)).isEqualTo(bytes);
                assertThat(rs.getTimestamp(2).toInstant()).isEqualTo(NOW);
                assertThat(rs.getTimestamp(3).toInstant()).isEqualTo(response.expiresAt());
                return row;
            }, response.registrationChallengeId(), user, key);

        when(clock.instant()).thenReturn(response.expiresAt());
        SqlTrace.statements.clear();
        assertThatThrownBy(() -> deviceRegistrationService.issueRegistrationChallenge(user, key))
            .isInstanceOf(RegistrationChallengeExpiredException.class);
        assertReadOnlyReplay();
    }

    /** Ответ первой команды потерян после возврата из транзакционного прокси. */
    @Test
    void lostResponseIsRecoveredFromCommittedRow() {
        deviceRegistrationService.issueRegistrationChallenge(user, key);
        RegistrationChallengeResponse committed = jdbcTemplate.queryForObject("""
            select id, challenge, expires_at from device_registration_challenges
             where user_id = ? and idempotency_key = ?
            """, (rs, row) -> new RegistrationChallengeResponse(rs.getObject(1, UUID.class),
                Base64.getUrlEncoder().withoutPadding().encodeToString(rs.getBytes(2)),
                rs.getTimestamp(3).toInstant()), user, key);

        RegistrationChallengeResult replay = deviceRegistrationService.issueRegistrationChallenge(user, key);
        assertThat(replay.created()).isFalse();
        assertThat(replay.response()).isEqualTo(committed);
        assertThat(issueCount()).isOne();
        verify(registrationChallengeGenerator).generate();
    }

    @Test
    void consumedWinsEvenAfterExpiration() {
        deviceRegistrationService.issueRegistrationChallenge(user, key);
        concurrentRequests.consume(user, key);
        for (Instant instant : List.of(NOW, NOW.plusSeconds(301))) {
            when(clock.instant()).thenReturn(instant);
            SqlTrace.statements.clear();
            assertThatThrownBy(() -> deviceRegistrationService.issueRegistrationChallenge(user, key))
                .isInstanceOf(RegistrationChallengeConsumedException.class);
            assertReadOnlyReplay();
        }
    }

    @Test
    void slidingWindowIncludesExpiredAndConsumedButNotReplaysAcrossPhones() {
        deviceRegistrationService.issueRegistrationChallenge(user, key);
        concurrentRequests.consume(user, key);
        when(clock.instant()).thenReturn(NOW.plusSeconds(1));
        for (int i = 0; i < 8; i++) {
            assertThat(deviceRegistrationService.issueRegistrationChallenge(user, UUID.randomUUID()).created()).isTrue();
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(3500));
        UUID anotherPhoneKey = UUID.randomUUID();
        RegistrationChallengeResponse tenth = deviceRegistrationService.issueRegistrationChallenge(user, anotherPhoneKey).response();
        assertWait(100);
        assertThat(deviceRegistrationService.issueRegistrationChallenge(user, anotherPhoneKey).response()).isEqualTo(tenth);
        RegistrationChallengeResponse another = deviceRegistrationService.issueRegistrationChallenge(UUID.randomUUID(), anotherPhoneKey)
            .response();
        assertThat(another.registrationChallengeId()).isNotEqualTo(tenth.registrationChallengeId());
        assertThat(another.challenge()).isNotEqualTo(tenth.challenge());
        when(clock.instant()).thenReturn(NOW.plusMillis(3598999));
        assertWait(2);
        when(clock.instant()).thenReturn(NOW.plusSeconds(3600).minusNanos(1_000));
        assertWait(1);
        when(clock.instant()).thenReturn(NOW.plusSeconds(3600));
        assertThat(deviceRegistrationService.issueRegistrationChallenge(user, UUID.randomUUID()).created()).isTrue();
        assertWait(1);
        when(clock.instant()).thenReturn(NOW.plusSeconds(3602));
        assertThat(deviceRegistrationService.issueRegistrationChallenge(user, UUID.randomUUID()).created()).isTrue();
    }

    @Test
    void customLifetimeAndReducedLimitUseTheLatestIssues() {
        when(deviceRegistrationProperties.challengeTtl()).thenReturn(Duration.ofSeconds(41));
        RegistrationChallengeResponse first = deviceRegistrationService.issueRegistrationChallenge(user, key).response();
        assertThat(first.expiresAt()).isEqualTo(NOW.plusSeconds(41));
        when(clock.instant()).thenReturn(NOW.plusSeconds(10));
        RegistrationChallengeResponse second = deviceRegistrationService.issueRegistrationChallenge(user, UUID.randomUUID()).response();
        assertThat(second.challenge()).isNotEqualTo(first.challenge());
        when(deviceRegistrationProperties.maxRequestsPerHour()).thenReturn(1);
        assertWait(3600);
        assertThat(deviceRegistrationService.issueRegistrationChallenge(user, key).response()).isEqualTo(first);
    }

    private void assertWait(long seconds) {
        SqlTrace.statements.clear();
        assertThatThrownBy(() -> deviceRegistrationService.issueRegistrationChallenge(user, UUID.randomUUID()))
            .isInstanceOfSatisfying(RegistrationRateLimitExceededException.class,
                failure -> assertThat(failure.getRetryAfterSeconds()).isEqualTo(seconds));
        assertReadOnlyReplay();
    }

    private void assertReadOnlyReplay() {
        assertThat(SqlTrace.statements).satisfiesExactly(
            sql -> assertThat(sql).contains("pg_advisory_xact_lock"),
            sql -> assertThat(sql).contains("for share"));
    }

    @Test
    void sameKeyWaitsForCommitAndReturnsExactlyOneIssue() throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<RegistrationChallengeResult> pending = concurrentRequests.issueAndQueue(
                user, key, key, executor);
            RegistrationChallengeResult replay = pending.get(5, SECONDS);
            assertThat(replay.created()).isFalse();
            assertThat(replay.response()).isEqualTo(deviceRegistrationService.issueRegistrationChallenge(user, key).response());
            assertThat(issueCount()).isOne();
            verify(registrationChallengeGenerator, times(2)).generate();
        }
    }

    @Test
    void lastSlotSharedAcrossKeysAndClockReadAfterLock() throws Exception {
        for (int i = 0; i < 9; i++) {
            deviceRegistrationService.issueRegistrationChallenge(user, UUID.randomUUID());
        }
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<RegistrationChallengeResult> pending = concurrentRequests.issueAndQueue(
                user, key, UUID.randomUUID(), executor);
            assertThatThrownBy(() -> pending.get(5, SECONDS))
                .hasCauseInstanceOf(RegistrationRateLimitExceededException.class)
                .cause().extracting("retryAfterSeconds").isEqualTo(3599L);
            assertThat(issueCount()).isEqualTo(10);
        }
    }

    @Test
    void rollbackReleasesLockAndLeavesNoIssue() {
        assertThatThrownBy(() -> concurrentRequests.issueAndFail(user, key))
            .isInstanceOf(IllegalStateException.class).hasMessage("rollback");
        assertThat(issueCount()).isZero();
        assertThat(deviceRegistrationService.issueRegistrationChallenge(user, key).created()).isTrue();
        assertThat(issueCount()).isOne();
    }

    @Test
    void concurrentReplayWaitsForConsumptionAndObservesIt() throws Exception {
        deviceRegistrationService.issueRegistrationChallenge(user, key);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<RegistrationChallengeResult> pending = concurrentRequests.consumeAndQueue(user, key, executor);
            assertThatThrownBy(() -> pending.get(5, SECONDS))
                .hasCauseInstanceOf(RegistrationChallengeConsumedException.class);
        }
    }

    @Test
    void replayExpiresWhileWaitingForRowLock() throws Exception {
        Instant expiresAt = deviceRegistrationService.issueRegistrationChallenge(user, key).response().expiresAt();
        when(clock.instant()).thenReturn(expiresAt.minusMillis(50));
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            var pending = concurrentRequests.lockUntilExpiry(user, key, executor, expiresAt);
            assertThatThrownBy(() -> pending.get(5, SECONDS))
                .hasCauseInstanceOf(RegistrationChallengeExpiredException.class);
            assertThat(issueCount()).isOne();
            verify(registrationChallengeGenerator).generate();
        }
    }

    private int issueCount() {
        return jdbcTemplate.queryForObject("select count(*) from device_registration_challenges where user_id = ?",
            Integer.class, user);
    }

    /** Оставляет первую транзакцию открытой до фактического ожидания второго соединения в PostgreSQL. */
    @TestComponent
    @RequiredArgsConstructor
    static class ConcurrentRequests {
        private final DeviceRegistrationService deviceRegistrationService;
        private final JdbcTemplate jdbcTemplate;
        private final EntityManager entityManager;
        private final Clock clock;

        @Transactional
        public Future<RegistrationChallengeResult> issueAndQueue(UUID user, UUID key, UUID otherKey,
                                                                 ExecutorService executor) throws Exception {
            assertThat(deviceRegistrationService.issueRegistrationChallenge(user, key).created()).isTrue();
            Future<RegistrationChallengeResult> pending = executor.submit(
                () -> deviceRegistrationService.issueRegistrationChallenge(user, otherKey));
            awaitLock("advisory");
            when(clock.instant()).thenReturn(NOW.plusSeconds(1));
            Future<RegistrationChallengeResult> independent = executor.submit(
                () -> deviceRegistrationService.issueRegistrationChallenge(UUID.randomUUID(), key));
            assertThat(independent.get(5, SECONDS).created()).isTrue();
            return pending;
        }

        @Transactional
        public void issueAndFail(UUID user, UUID key) {
            deviceRegistrationService.issueRegistrationChallenge(user, key);
            entityManager.flush();
            throw new IllegalStateException("rollback");
        }

        @Transactional
        public Future<RegistrationChallengeResult> consumeAndQueue(UUID user, UUID key, ExecutorService executor) {
            consume(user, key);
            Future<RegistrationChallengeResult> pending = executor.submit(
                () -> deviceRegistrationService.issueRegistrationChallenge(user, key));
            awaitLock("transactionid");
            return pending;
        }

        @Transactional
        public void consume(UUID user, UUID key) {
            UUID device = UUID.randomUUID();
            jdbcTemplate.update("""
                insert into trusted_capture_devices
                    (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
                values (?, ?, ?, ?, 'ACTIVE', 'LOCAL', ?)
                """, device, user, new byte[32], device.toString().getBytes(StandardCharsets.UTF_8),
                Timestamp.from(NOW));
            assertThat(jdbcTemplate.update("""
                update device_registration_challenges set consumed_at = ?, device_id = ?
                 where user_id = ? and idempotency_key = ?
                """, Timestamp.from(NOW), device, user, key)).isOne();
        }

        /** Удерживает строку без погашения, пока повтор не дойдёт до FOR SHARE. */
        @Transactional
        public Future<RegistrationChallengeResult> lockUntilExpiry(UUID user, UUID key, ExecutorService executor,
                                                                    Instant expiresAt) {
            jdbcTemplate.queryForObject("""
                select id from device_registration_challenges
                 where user_id = ? and idempotency_key = ? for update
                """, UUID.class, user, key);
            var pending = executor.submit(() -> deviceRegistrationService.issueRegistrationChallenge(user, key));
            awaitLock("transactionid");
            when(clock.instant()).thenReturn(expiresAt);
            return pending;
        }

        private void awaitLock(String type) {
            await().atMost(Duration.ofSeconds(5)).until(() -> jdbcTemplate.queryForObject(
                "select exists(select 1 from pg_locks where locktype = ? and not granted)", Boolean.class, type));
        }
    }
}
