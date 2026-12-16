package io.github.returnaction.fitness.challenge.start.service;

import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.program.entity.CancellationReason;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;
import io.github.returnaction.fitness.challenge.proof.service.ProofAuthorizationService;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.shared.grpc.SecureGrpcServer;
import io.github.returnaction.fitness.challenge.start.configuration.ChallengeStartLockConfiguration;
import io.github.returnaction.fitness.challenge.start.scheduler.ChallengeStartScheduler;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class ChallengeStartServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T19:05:00Z");
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired ChallengeStartService service;
    @Autowired TaskProgressService taskProgressService;
    @Autowired ProofAuthorizationService proofAuthorizationService;
    @Autowired ChallengeRepository challenges;
    @Autowired ChallengeParticipantRepository participants;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;
    @Autowired DataSource dataSource;
    @Autowired LockProvider locks;
    @MockitoBean SecureGrpcServer secureGrpcServer;
    @MockitoBean Clock clock;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean AccountsProfileClient profiles;
    @MockitoBean ExerciseCatalogClient catalog;
    private final UUID author = UUID.randomUUID();

    @BeforeEach
    void setApplicationTime() {
        jdbc.sql("truncate challenges cascade").update();
        when(clock.instant()).thenReturn(NOW);
    }

    @AfterEach
    void noExternalCalls() {
        verifyNoInteractions(coins, profiles, catalog);
    }

    @Test
    void createsAllPairsAtomicallyAndNeverResetsAnUploadOnRetry() {
        UUID group = create(ChallengeMode.GROUP, 2, 4, 3, NOW);
        UUID cancelled = create(ChallengeMode.GROUP, 3, 4, 2, NOW);
        jdbc.sql("""
            insert into challenge_tasks(id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                         target_snapshot, exercise_snapshot)
            select gen_random_uuid(), d.id, n, 2, 2, 10, '{"metric":"REPETITIONS","value":10,"unit":"REP"}',
                   '{"schemaVersion":1,"exerciseId":2,"variationId":2,"exerciseName":"Push-ups",
                     "variationName":"Standard","description":"Push-ups","instructions":"Keep straight."}'
            from challenge_days d cross join generate_series(1,2) as n
            """).update();
        jdbc.sql("alter table participant_task_states add constraint fail_start check (false)").update();
        try {
            assertThatThrownBy(() -> service.startOrCancelChallenge(group)).isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            jdbc.sql("alter table participant_task_states drop constraint fail_start").update();
        }
        assertOpenWithoutRefunds(group, 3);
        service.startOrCancelChallenge(group);
        service.startOrCancelChallenge(cancelled);
        assertThat(jdbc.sql("select status from participant_task_states").query(String.class).list())
            .hasSize(12).containsOnly("NOT_STARTED");
        assertThat(jdbc.sql("""
            select count(*) from challenge_participants p
            join challenge_days d on d.challenge_id=p.challenge_id
            join challenge_tasks t on t.challenge_day_id=d.id
            join participant_task_states s on s.participant_id=p.id and s.task_id=t.id
            where p.challenge_id=?
            """).param(group).query(Integer.class).single()).isEqualTo(12);
        UUID task = jdbc.sql("""
            select t.id from challenge_tasks t join challenge_days d on t.challenge_day_id=d.id
            where d.challenge_id=? and d.day_number=1 and t.position=1
            """).param(group).query(UUID.class).single();
        assertThat(proofAuthorizationService.beginProofUpload(UUID.randomUUID(), UUID.randomUUID(), task, author)
            .authorization()).isPresent();
        service.startOrCancelChallenge(group);
        assertThat(jdbc.sql("select task_id from participant_task_states where status='UNDER_REVIEW'")
            .query(UUID.class).list()).containsExactly(task);
        when(clock.instant()).thenReturn(NOW.plus(Duration.ofDays(2)));
        taskProgressService.expireMissedTasks();
        assertThat(jdbc.sql("""
            select d.day_number from challenge_participants p join challenge_days d on d.id=p.eliminated_day_id
            where p.challenge_id=? and p.status='ELIMINATED'
            """).param(group).query(Integer.class).list()).containsExactly(1, 1, 1);
        assertThat(jdbc.sql("select count(*) from participant_task_states where status='FAILED'")
            .query(Integer.class).single()).isEqualTo(11);
    }

    @Test
    void fullScheduledGroupWaitsUntilDeadline() {
        UUID id = create(ChallengeMode.GROUP, 2, 3, 3, NOW.plusSeconds(600));
        service.startOrCancelChallenge(id);
        assertOpenWithoutRefunds(id, 3);
    }

    @Test
    void schedulerSelectsOnlyScheduledChallengesWhoseStartTimeHasArrived() {
        create(ChallengeMode.HEAD_TO_HEAD, 2, 2, 2, null);
        create(ChallengeMode.GROUP, 2, 3, 3, null);
        create(ChallengeMode.GROUP, 2, 3, 3, NOW.plusSeconds(1));
        UUID due = create(ChallengeMode.GROUP, 2, 3, 2, NOW);
        assertThat(challenges.findChallengesReadyToStartAtSchedule(NOW, new UUID(0, 0), Limit.of(20)))
            .containsExactly(due);
    }

    @Test
    void processesDueScheduledChallengesAndKeepsTheOriginalDecisionOnRetry() {
        ChallengeStartScheduler scheduler = new ChallengeStartScheduler(locks, challenges, service, clock);
        UUID duel = create(ChallengeMode.HEAD_TO_HEAD, 2, 2, 2, NOW);
        UUID group = create(ChallengeMode.GROUP, 2, 3, 2, NOW);
        UUID incomplete = create(ChallengeMode.GROUP, 2, 3, 2, null);
        UUID future = create(ChallengeMode.GROUP, 2, 2, 2, NOW.plusSeconds(600));
        UUID cancelled = create(ChallengeMode.GROUP, 3, 3, 2, NOW);
        scheduler.checkChallenges();
        List<UUID> commands = members(cancelled).stream().map(ChallengeParticipantEntity::getRefundOperationId).toList();
        assertThat(commands).hasSize(2).doesNotContainNull().doesNotHaveDuplicates();

        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        scheduler.checkChallenges();
        for (UUID id : List.of(duel, group)) {
            service.startOrCancelChallenge(id); // ID был выбран до старта другой подой.
            ChallengeEntity started = challenges.findById(id).orElseThrow();
            assertThat(started.getStatus()).isEqualTo(ChallengeStatus.ACTIVE);
            assertThat(started.getStartedAt()).isEqualTo(NOW);
            assertThat(jdbc.sql("""
                select count(*) from challenge_days where challenge_id = ?
                and opens_at = ?::timestamptz + (day_number - 1) * interval '24 hours'
                and deadline_at = opens_at + interval '24 hours'
                """).param(id).param(java.sql.Timestamp.from(NOW)).query(Integer.class).single()).isEqualTo(2);
        }
        service.startOrCancelChallenge(cancelled);
        assertThat(members(cancelled)).extracting(ChallengeParticipantEntity::getRefundOperationId)
            .containsExactlyElementsOf(commands);
        assertOpenWithoutRefunds(incomplete, 2);
        assertOpenWithoutRefunds(future, 2);
    }

    @Test
    void startsOtherGroupsWhileTheFirstIsLockedThenReturnsToIt() {
        ChallengeStartScheduler scheduler = new ChallengeStartScheduler(locks, challenges, service, clock);
        Instant cutoff = NOW.minusSeconds(300);
        List<UUID> groups = java.util.stream.IntStream.range(0, 3)
            .mapToObj(i -> create(ChallengeMode.GROUP, 2, 3, 2, cutoff))
            .sorted(Comparator.comparing(UUID::toString)).toList();
        UUID busy = groups.getFirst();
        tx.executeWithoutResult(ignored -> {
            challenges.lockById(busy).orElseThrow();
            CompletableFuture.runAsync(scheduler::checkChallenges).orTimeout(15, TimeUnit.SECONDS).join();
            assertOpenWithoutRefunds(busy, 2);
            for (UUID id : groups.subList(1, 3)) {
                assertThat(challenges.findById(id).orElseThrow().getStatus()).isEqualTo(ChallengeStatus.ACTIVE);
            }
        });
        scheduler.checkChallenges();
        ChallengeEntity started = challenges.findById(busy).orElseThrow();
        assertThat(started.getScheduledStartAt()).isEqualTo(cutoff);
        assertThat(started.getStartedAt()).isEqualTo(NOW);
    }

    @Test
    void anotherInstanceTakesOverAfterTheOwnerStops() {
        // Первая пода выполнила решение и остановилась до снятия блокировки.
        LockProvider interruptedOwner = config -> locks.lock(new LockConfiguration(
            NOW, config.getName(), Duration.ofSeconds(4), Duration.ZERO)).map(held -> () -> {});
        ChallengeStartScheduler first = new ChallengeStartScheduler(interruptedOwner, challenges, service, clock);
        LockProvider otherLocks = new ChallengeStartLockConfiguration().challengeLockProvider(dataSource);
        ChallengeStartScheduler other = new ChallengeStartScheduler(otherLocks, challenges, service, clock);
        UUID duel = create(ChallengeMode.HEAD_TO_HEAD, 2, 2, 2, NOW);
        first.checkChallenges();
        assertThat(challenges.findById(duel).orElseThrow().getStartedAt()).isEqualTo(NOW);
        UUID id = create(ChallengeMode.GROUP, 2, 3, 2, NOW);
        other.checkChallenges();
        assertOpenWithoutRefunds(id, 2);
        Awaitility.await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            other.checkChallenges();
            assertThat(challenges.findById(id).orElseThrow().getStartedAt()).isEqualTo(NOW);
        });
    }

    @Test
    void continuesWithRemainingChallengesInTheNextBatch() {
        ChallengeStartScheduler scheduler = new ChallengeStartScheduler(locks, challenges, service, clock);
        for (int i = 0; i < 21; i++) {
            create(ChallengeMode.HEAD_TO_HEAD, 2, 2, 2, NOW);
        }
        scheduler.checkChallenges();
        assertThat(jdbc.sql("select count(*) from challenges where status='OPEN'").query(Integer.class).single())
            .isEqualTo(1);
        scheduler.checkChallenges();
        assertThat(jdbc.sql("select count(*) from challenges where status='ACTIVE'").query(Integer.class).single())
            .isEqualTo(21);
    }

    @Test
    void lateGroupStartsAtApplicationTimeWithNoUpperLimit() {
        Instant scheduledAt = NOW.minus(Duration.ofMinutes(5));
        UUID id = create(ChallengeMode.GROUP, 3, null, 3, scheduledAt);
        service.startOrCancelChallenge(id);
        ChallengeEntity started = challenges.findById(id).orElseThrow();
        assertThat(started.getStatus()).isEqualTo(ChallengeStatus.ACTIVE);
        assertThat(started.getCancellationReason()).isNull();
        assertThat(started.getScheduledStartAt()).isEqualTo(scheduledAt);
        assertThat(started.getStartedAt()).isEqualTo(NOW);
        assertThat(jdbc.sql("""
            select day_number from challenge_days where challenge_id=?
            and opens_at = ?::timestamptz + (day_number - 1) * interval '24 hours'
            and deadline_at = opens_at + interval '24 hours' order by day_number
            """).param(id).param(java.sql.Timestamp.from(started.getStartedAt())).query(Integer.class).list())
            .containsExactly(1, 2);
        assertThat(members(id)).hasSize(3).allSatisfy(member -> {
            assertThat(member.getStatus()).isEqualTo(ChallengeParticipantStatus.ACTIVE);
            assertThat(member.getRefundStatus()).isNull();
        });
        service.startOrCancelChallenge(id);
        assertThat(challenges.findById(id).orElseThrow().getStartedAt()).isEqualTo(started.getStartedAt());
    }

    @Test
    void cancelsGroupAndAssignsOneRefundPerMemberIncludingAuthor() {
        UUID id = create(ChallengeMode.GROUP, 3, 6, 2, NOW.minusSeconds(1));
        long originalVersion = challenges.findById(id).orElseThrow().getVersion();
        List<UUID> users = members(id).stream().map(ChallengeParticipantEntity::getUserId).toList();
        assertThat(users).contains(author);
        service.startOrCancelChallenge(id);
        ChallengeEntity cancelled = challenges.findById(id).orElseThrow();
        assertThat(cancelled.getStatus()).isEqualTo(ChallengeStatus.CANCELLED);
        assertThat(cancelled.getCancellationReason()).isEqualTo(CancellationReason.INSUFFICIENT_PARTICIPANTS);
        assertThat(cancelled.getStartedAt()).isNull();
        assertThat(cancelled.getVersion()).isEqualTo(originalVersion + 1);
        assertDaysWithoutDates(id);
        List<ChallengeParticipantEntity> after = members(id);
        assertThat(after).extracting(ChallengeParticipantEntity::getUserId).containsExactlyInAnyOrderElementsOf(users);
        assertThat(after).allSatisfy(member -> {
            assertThat(member.getStatus()).isEqualTo(ChallengeParticipantStatus.JOINED);
            assertThat(member.getRefundStatus()).isEqualTo(RefundStatus.PENDING);
            assertThat(member.getRefundNextAttemptAt()).isEqualTo(cancelled.getUpdatedAt());
            assertThat(member.getUpdatedAt()).isEqualTo(cancelled.getUpdatedAt());
            assertThat(member.getVersion()).isEqualTo(1L);
        });
        List<UUID> commands = after.stream().map(ChallengeParticipantEntity::getRefundOperationId).toList();
        assertThat(commands).hasSize(2).doesNotContainNull().doesNotHaveDuplicates();
        service.startOrCancelChallenge(id);
        List<ChallengeParticipantEntity> repeated = members(id);
        assertThat(repeated).extracting(ChallengeParticipantEntity::getRefundOperationId).containsExactlyElementsOf(commands);
        assertThat(repeated).allSatisfy(member -> {
            assertThat(member.getVersion()).isEqualTo(1L);
            assertThat(member.getRefundNextAttemptAt()).isEqualTo(cancelled.getUpdatedAt());
        });
        assertThat(challenges.findById(id).orElseThrow().getVersion()).isEqualTo(cancelled.getVersion());
    }

    @Test
    void duelRequiresBothParticipantsAtExactDeadline() {
        UUID alone = create(ChallengeMode.HEAD_TO_HEAD, 2, 2, 1, NOW);
        UUID full = create(ChallengeMode.HEAD_TO_HEAD, 2, 2, 2, NOW);
        service.startOrCancelChallenge(alone);
        assertThat(challenges.findById(alone).orElseThrow().getStatus()).isEqualTo(ChallengeStatus.CANCELLED);
        assertThat(members(alone)).singleElement().satisfies(member -> {
            assertThat(member.getUserId()).isEqualTo(author);
            assertThat(member.getRefundStatus()).isEqualTo(RefundStatus.PENDING);
        });
        assertOpenWithoutRefunds(full, 2);
        service.startOrCancelChallenge(full);
        assertThat(challenges.findById(full).orElseThrow().getStatus()).isEqualTo(ChallengeStatus.ACTIVE);
    }

    @Test
    void refundWriteFailureRollsBackCancellation() {
        UUID id = create(ChallengeMode.GROUP, 3, 6, 2, NOW.minusSeconds(1));
        // Сбой UPDATE в тестовой БД после записи отмены и до фиксации возвратов.
        jdbc.sql("alter table challenge_participants add constraint test_refund_failure "
            + "check (challenge_id <> '" + id + "' or refund_status is null) not valid").update();
        try {
            assertThatThrownBy(() -> service.startOrCancelChallenge(id)).isInstanceOf(DataIntegrityViolationException.class);
            assertOpenWithoutRefunds(id, 2);
        } finally {
            jdbc.sql("alter table challenge_participants drop constraint test_refund_failure").update();
        }
        service.startOrCancelChallenge(id);
        assertThat(members(id)).extracting(ChallengeParticipantEntity::getRefundStatus).containsOnly(RefundStatus.PENDING);
    }

    private UUID create(ChallengeMode mode, int min, Integer max, int joined, Instant scheduledAt) {
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(ignored -> {
            Instant createdAt = scheduledAt != null && scheduledAt.isBefore(NOW) ? scheduledAt.minusSeconds(60) : NOW;
            ChallengeEntity challenge = new ChallengeEntity(id, author, "Тест старта", null, mode, 100,
                min, max, (short) 2, scheduledAt == null ? ChallengeStartMode.WHEN_FULL : ChallengeStartMode.AT_SCHEDULE,
                scheduledAt, createdAt);
            challenge.addDay((short) 1, createdAt);
            challenge.addDay((short) 2, createdAt);
            challenges.save(challenge);
            participants.save(challenge.createAuthorParticipation(createdAt));
            for (int i = 1; i < joined; i++) {
                participants.save(challenge.join(UUID.randomUUID(), createdAt));
            }
        });
        return id;
    }

    private List<ChallengeParticipantEntity> members(UUID id) {
        List<UUID> ids = jdbc.sql("select id from challenge_participants where challenge_id=?")
            .param(id).query(UUID.class).list();
        return participants.findAllById(ids).stream()
            .sorted(Comparator.comparing(ChallengeParticipantEntity::getJoinSequence)).toList();
    }

    private void assertOpenWithoutRefunds(UUID id, int count) {
        ChallengeEntity challenge = challenges.findById(id).orElseThrow();
        assertThat(challenge.getStatus()).isEqualTo(ChallengeStatus.OPEN);
        assertThat(challenge.getCancellationReason()).isNull();
        assertThat(challenge.getStartedAt()).isNull();
        assertThat(members(id)).hasSize(count).allSatisfy(member -> {
            assertThat(member.getStatus()).isEqualTo(ChallengeParticipantStatus.JOINED);
            assertThat(member.getRefundOperationId()).isNull();
            assertThat(member.getRefundNextAttemptAt()).isNull();
            assertThat(member.getRefundStatus()).isNull();
        });
        assertDaysWithoutDates(id);
    }

    private void assertDaysWithoutDates(UUID id) {
        assertThat(jdbc.sql("select count(*) from challenge_days where challenge_id=? and opens_at is null and deadline_at is null")
            .param(id).query(Integer.class).single()).isEqualTo(2);
    }
}
