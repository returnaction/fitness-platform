package io.github.returnaction.fitness.challenge;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.AUTHORIZED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.OPERATION_ID_CONFLICT;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_DEADLINE_PASSED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_NOT_FOUND;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_UNAVAILABLE;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.UPLOAD_ALREADY_STARTED;
import static java.util.UUID.randomUUID;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.protobuf.Timestamp;
import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.discovery.service.MyTasksService;
import io.github.returnaction.fitness.challenge.progress.service.TaskProgressService;
import io.github.returnaction.fitness.challenge.proof.dto.ProofAuthorizationResult;
import io.github.returnaction.fitness.challenge.proof.entity.ChallengeProofAuthorizationEntity;
import io.github.returnaction.fitness.challenge.proof.repository.ChallengeProofAuthorizationRepository;
import io.github.returnaction.fitness.challenge.proof.service.ProofAuthorizationService;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.shared.grpc.SecureGrpcServer;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postgresql.util.PSQLException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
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

/** Два экземпляра Challenge с независимыми пулами, транзакциями и общей одноразовой БД. */
@Testcontainers
class ProofAuthorizationIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @SpringBootTest
    @Import(ConcurrentLocks.class)
    @ActiveProfiles("test")
    @MockitoBean(types = {Clock.class, ExerciseCatalogClient.class, CoinReservationClient.class,
        AccountsProfileClient.class, SecureGrpcServer.class})
    static class FirstInstance {
        @DynamicPropertySource
        static void database(DynamicPropertyRegistry registry) {
            ChallengeHttpTestSupport.configureDatabase(registry, POSTGRES);
        }
    }

    @TestPropertySource(properties = "spring.application.name=challenge-second")
    static class SecondInstance extends FirstInstance {}

    /** Удерживает блокировку только до момента, когда запросы обоих экземпляров ждут в PostgreSQL. */
    static class ConcurrentLocks {
        @Transactional
        public <T> T changeAccess(String change, UUID player, Supplier<T> startRequest) {
            switch (change) {
                case "participant" -> jdbc.update("update challenge_participants set status='ELIMINATED' where user_id=?", player);
                case "challenge" -> jdbc.update("update challenges set status='FINISHED'");
                case "deadline" -> jdbc.queryForObject("select id from challenge_participants where user_id=? for update",
                    UUID.class, player);
                case "pair" -> jdbc.queryForObject("""
                    select s.task_id from participant_task_states s
                    join challenge_participants p on p.id=s.participant_id where p.user_id=? for update of s
                    """, UUID.class, player);
            }
            return startRequest.get();
        }

        /** INSERT ждёт проверки внешнего ключа задания. Отзыв допусков других игроков остаётся доступен. */
        @Transactional
        public <T> T blockInserts(UUID taskId, Supplier<T> startRequests) {
            jdbc.queryForObject("select id from challenge_tasks where id = ? for update", UUID.class, taskId);
            return startRequests.get();
        }

        /** Удерживает конкретную пару до пересечения срока апелляции по другому заданию. */
        @Transactional
        public <T> T holdTask(UUID taskId, UUID player, Supplier<T> request) {
            jdbc.queryForObject("""
                select s.task_id from participant_task_states s join challenge_participants p on p.id=s.participant_id
                where p.user_id=? and s.task_id=? for update of s
                """, UUID.class, player, taskId);
            return request.get();
        }
    }

    private static TestContext first;
    private static TestContext second;
    private static JdbcTemplate jdbc;
    private static ConcurrentLocks locks;
    private static ProofAuthorizationService one;
    private static ProofAuthorizationService two;
    private static TaskProgressService deadlines;
    private static final Instant DEADLINE = Instant.parse("2026-12-14T19:05:00Z");
    private final AtomicReference<Instant> now = new AtomicReference<>(DEADLINE.minusSeconds(1));
    private final UUID challenge = randomUUID();
    private final UUID task = randomUUID();
    private final UUID player = randomUUID();
    private final UUID other = randomUUID();
    private final UUID operation = randomUUID();
    private final UUID submission = randomUUID();

    @BeforeAll
    static void startInstances() {
        first = new TestContextManager(FirstInstance.class).getTestContext();
        second = new TestContextManager(SecondInstance.class).getTestContext();
        ApplicationContext primary = first.getApplicationContext();
        jdbc = primary.getBean(JdbcTemplate.class);
        locks = primary.getBean(ConcurrentLocks.class);
        one = primary.getBean(ProofAuthorizationService.class);
        two = second.getApplicationContext().getBean(ProofAuthorizationService.class);
        deadlines = second.getApplicationContext().getBean(TaskProgressService.class);
        assertThat(two).isNotSameAs(one);
    }

    @AfterAll
    static void closeInstances() {
        second.markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
        first.markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
    }

    @BeforeEach
    void prepare() {
        for (TestContext instance : List.of(first, second)) {
            when(instance.getApplicationContext().getBean(Clock.class).instant()).thenAnswer(call -> now.get());
        }
        jdbc.execute("truncate challenges cascade");
        createChallenge(challenge, player);
        addParticipant(challenge, other, 2, "AWAITING_DECISION");
        UUID day = randomUUID();
        jdbc.update("""
            insert into challenge_days(id, challenge_id, day_number, opens_at, deadline_at)
            values (?, ?, 2, '2026-12-13T19:05:00Z', ?)
            """, day, challenge, java.sql.Timestamp.from(DEADLINE));
        jdbc.update("""
            insert into challenge_tasks(id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                        exercise_snapshot, target_snapshot)
            values (?, ?, 1, 2, 2, 10,
              '{"schemaVersion":1,"exerciseId":2,"variationId":2,"exerciseName":"Push-ups",
                "variationName":"Standard","description":"Published","instructions":"Keep your body straight",
                "target":{"metric":"REPETITIONS","value":10,"unit":"REP"}}',
              '{"metric":"REPETITIONS","value":10,"unit":"REP"}')
            """, task, day);
        initializeProgress(task);
    }

    /** Воспроизводит набор пар, который при старте создаёт ChallengeStartService. */
    private void initializeProgress(UUID taskId) {
        jdbc.update("""
            insert into participant_task_states(participant_id, task_id)
            select id, ? from challenge_participants where challenge_id = ?
            """, taskId, challenge);
    }

    private void createChallenge(UUID id, UUID creator) {
        jdbc.update("""
            insert into challenges(id, creator_user_id, title, mode, status, stake_amount, min_participants,
                                   max_participants, duration_days, start_mode, extension_max_count)
            values (?, ?, 'Duel', 'HEAD_TO_HEAD', 'ACTIVE', 10, 2, 2, 2, 'WHEN_FULL', 0)
            """, id, creator);
        addParticipant(id, creator, 1, "ACTIVE");
    }

    private void addParticipant(UUID id, UUID user, int sequence, String status) {
        jdbc.update("""
            insert into challenge_participants(id, challenge_id, user_id, status, joined_at, join_sequence)
            values (gen_random_uuid(), ?, ?, ?, '2026-12-11T19:05:00Z', ?)
            """, id, user, status, sequence);
    }

    @AfterEach
    void noCatalogCalls() {
        for (TestContext instance : List.of(first, second)) {
            verifyNoInteractions(instance.getApplicationContext().getBean(ExerciseCatalogClient.class));
        }
    }

    @Test
    void recoversPublishedSnapshotAndOriginalTimesEvenAfterTheUploadWindowAndElimination() {
        now.set(DEADLINE.minusNanos(1));
        var issued = insert(one, operation, submission, player);
        var proof = issued.authorization().orElseThrow();
        assertThat(issued.outcome()).isEqualTo(AUTHORIZED);
        assertThat(proof.getChallengeId()).isEqualTo(challenge.toString());
        assertThat(proof.getTaskId()).isEqualTo(task.toString());
        assertThat(proof.getSubmissionId()).isEqualTo(submission.toString());
        assertThat(proof.getParticipantId()).isEqualTo(jdbc.queryForObject(
            "select id::text from challenge_participants where user_id=?", String.class, player));
        assertThat(instant(proof.getUploadStartedAt())).isEqualTo(DEADLINE.minusNanos(1000));
        assertThat(instant(proof.getTaskDeadlineAt())).isEqualTo(DEADLINE);
        assertThat(instant(proof.getUploadDeadlineAt())).isEqualTo(DEADLINE.plusSeconds(3600));
        assertThat(proof.getTaskSnapshotVersion()).isOne();
        assertThat(proof.getTaskSnapshot().getDayNumber()).isEqualTo(2);
        assertThat(proof.getTaskSnapshot().getDescription()).isEqualTo("Published");
        assertThat(proof.getTaskSnapshot().getTarget().getValue()).isEqualTo(10);
        when(second.getApplicationContext().getBean(ExerciseCatalogClient.class).getCatalog(anyString()))
            .thenReturn(MyTasksProgramFixture.catalog());
        for (Instant retry : List.of(DEADLINE.minusNanos(1), DEADLINE.plusSeconds(60),
                DEADLINE.plusSeconds(3601), DEADLINE.plus(1, ChronoUnit.DAYS))) {
            now.set(retry);
            assertThat(call(two, operation, submission, task, player)).isEqualTo(issued);
        }
        jdbc.update("update challenge_participants set status='ELIMINATED' where user_id=?", player);
        jdbc.update("update challenges set status='FINISHED'");
        assertThat(call(two, operation, submission, task, player)).isEqualTo(issued);
        assertThat(rows()).isOne();
    }

    @Test
    void missingTaskAndParticipantFromAnotherChallengeCannotReadExistingAuthorization() {
        insert(one, operation, submission, player);
        UUID outsider = randomUUID();
        createChallenge(randomUUID(), outsider);
        assertThat(call(two, operation, submission, task, outsider).outcome()).isEqualTo(TASK_NOT_FOUND);
        assertThat(call(two, operation, submission, randomUUID(), player).outcome()).isEqualTo(TASK_NOT_FOUND);
        assertThat(rows()).isOne();
    }

    @Test
    void cannotReuseBothIdsForAnotherTaskOfTheSameParticipant() {
        UUID anotherTask = randomUUID();
        jdbc.update("""
            insert into challenge_tasks(id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                        exercise_snapshot, target_snapshot)
            select ?, challenge_day_id, 2, exercise_id, variation_id, target_value, exercise_snapshot, target_snapshot
            from challenge_tasks where id = ?
            """, anotherTask, task);
        initializeProgress(anotherTask);
        insert(one, operation, submission, player);
        assertThat(call(two, operation, submission, anotherTask, player).outcome()).isEqualTo(OPERATION_ID_CONFLICT);
        assertThat(jdbc.queryForList("select task_id from challenge_proof_authorizations", UUID.class))
            .containsExactly(task);
    }

    @Test
    void checksAllMatchesWithoutDisclosingAnotherPlayersData() {
        var issued = insert(one, operation, submission, player).authorization().orElseThrow();
        assertThat(call(two, randomUUID(), randomUUID(), task, player).outcome()).isEqualTo(UPLOAD_ALREADY_STARTED);
        assertThat(call(two, operation, randomUUID(), task, player).outcome()).isEqualTo(OPERATION_ID_CONFLICT);
        assertThat(call(two, randomUUID(), submission, task, player).outcome()).isEqualTo(OPERATION_ID_CONFLICT);
        assertThat(call(two, operation, submission, task, other).outcome()).isEqualTo(OPERATION_ID_CONFLICT);
        UUID secondOperation = randomUUID();
        UUID secondSubmission = randomUUID();
        assertThat(insert(two, secondOperation, secondSubmission, other).outcome()).isEqualTo(AUTHORIZED);
        assertThat(call(one, operation, secondSubmission, task, player).outcome()).isEqualTo(OPERATION_ID_CONFLICT);
        UUID participant = UUID.fromString(issued.getParticipantId());
        var repository = first.getApplicationContext().getBean(ChallengeProofAuthorizationRepository.class);
        assertThat(repository.findMatches(secondOperation, secondSubmission, participant, task))
            .extracting(ChallengeProofAuthorizationEntity::getOperationId)
            .containsExactlyInAnyOrder(operation, secondOperation);
        assertThat(call(one, secondOperation, secondSubmission, task, player).outcome()).isEqualTo(OPERATION_ID_CONFLICT);
        assertThat(rows()).isEqualTo(2);
    }

    @Test
    void lostCommitAcknowledgementCanBeRecoveredOnAnotherInstance() {
        CommitFaultDriver.fault.set(CommitFaultDriver.Fault.AFTER_COMMIT);
        try {
            assertThatThrownBy(() -> one.beginProofUpload(operation, submission, task, player))
                .hasRootCauseInstanceOf(java.sql.SQLTransientConnectionException.class);
        } finally {
            CommitFaultDriver.fault.remove();
        }
        String id = jdbc.queryForObject("select id::text from challenge_proof_authorizations", String.class);
        assertThat(progress(player)).isEqualTo("UNDER_REVIEW/ACTIVE");
        now.set(DEADLINE.plusSeconds(60));
        var recovered = call(two, operation, submission, task, player).authorization().orElseThrow();
        assertThat(recovered.getAuthorizationId()).isEqualTo(id);
        assertThat(instant(recovered.getUploadDeadlineAt())).isEqualTo(DEADLINE.plusSeconds(3600));
        assertThat(rows()).isOne();
    }

    @Test
    void failedInsertRollsBackAndLateRetryIsANewRequest() {
        jdbc.execute("alter table challenge_proof_authorizations add constraint test_fail check (false)");
        try {
            assertThatThrownBy(() -> one.beginProofUpload(operation, submission, task, player))
                .hasRootCauseInstanceOf(PSQLException.class);
        } finally {
            jdbc.execute("alter table challenge_proof_authorizations drop constraint test_fail");
        }
        assertThat(rows()).isZero();
        assertThat(progress(player)).isEqualTo("NOT_STARTED/ACTIVE");
        for (Instant late : List.of(DEADLINE, DEADLINE.plusSeconds(2))) {
            now.set(late);
            assertThat(call(two, operation, submission, task, player).outcome()).isEqualTo(TASK_DEADLINE_PASSED);
        }
        assertThat(rows()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"participant, TASK_UNAVAILABLE", "challenge, TASK_UNAVAILABLE",
        "deadline, TASK_DEADLINE_PASSED", "pair, TASK_DEADLINE_PASSED"})
    void rechecksStatusAndTimeAfterWaiting(String change, BeginProofUploadOutcome expected) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = locks.changeAccess(change, player, () -> {
                var request = executor.submit(() -> call(two, operation, submission, task, player));
                awaitBlockedQueries(1);
                if (change.equals("deadline") || change.equals("pair")) {
                    now.set(DEADLINE);
                }
                return request;
            });
            assertThat(pending.get(10, SECONDS).outcome()).isEqualTo(expected);
            assertThat(rows()).isZero();
        }
    }

    @Test
    void previousMissBlocksUploadBeforeEliminationRuns() {
        previousTask();
        assertThat(call(one, operation, submission, task, player).outcome()).isEqualTo(TASK_UNAVAILABLE);
        assertThat(progress(player)).isEqualTo("NOT_STARTED/ACTIVE");
        assertThat(rows()).isZero();
    }

    @Test
    void expiredAppealBlocksNewDayAfterLockWaitBeforeCronButKeepsOriginalAuthorization() throws Exception {
        MyTasksService myTasks = first.getApplicationContext().getBean(MyTasksService.class);
        ChallengeTaskAccessService access = first.getApplicationContext().getBean(ChallengeTaskAccessService.class);
        UUID previous = previousTask();
        Instant expires = DEADLINE.minusSeconds(30);
        Instant decisionTime = expires.minus(1, ChronoUnit.DAYS);
        now.set(decisionTime.minusSeconds(10));
        ProofAuthorizationResult issued = one.beginProofUpload(operation, submission, previous, player);
        assertThat(issued.outcome()).isEqualTo(AUTHORIZED);
        jdbc.update("""
            update challenge_proof_authorizations set admission_id=gen_random_uuid(), admission_version=1,
                   asset_id=gen_random_uuid(), admission_state='ADMITTED', decision_id=gen_random_uuid(),
                   verdict='DISAPPROVE_TECHNIQUE', reason='Нарушена техника', decided_at=cast(? as timestamptz)
             where submission_id=?
            """, decisionTime.toString(), submission);
        jdbc.update("update challenge_participants set status='AWAITING_DECISION' where user_id=?", player);
        jdbc.update("update participant_task_states set status='AWAITING_APPEAL' where task_id=? and status='UNDER_REVIEW'",
            previous);
        now.set(expires.minusNanos(1));
        assertThat(myTasks.getMyTasks(player).items()).hasSize(1);
        assertThat(access.checkTaskAccess(player, task).orElseThrow().outcome()).isEqualTo(TaskAccessResult.Outcome.ALLOWED);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<ProofAuthorizationResult> result = locks.holdTask(task, player, () -> {
                Future<ProofAuthorizationResult> pending =
                    pool.submit(() -> call(two, randomUUID(), randomUUID(), task, player));
                awaitBlockedQueries(1);
                now.set(expires);
                return pending;
            });
            assertThat(result.get(10, SECONDS).outcome()).isEqualTo(TASK_UNAVAILABLE);
        }
        assertThat(myTasks.getMyTasks(player).items()).isEmpty();
        assertThat(access.checkTaskAccess(player, task).orElseThrow().outcome())
            .isEqualTo(TaskAccessResult.Outcome.UNAVAILABLE);
        assertThat(progress(player)).isEqualTo("NOT_STARTED/AWAITING_DECISION");
        assertThat(one.beginProofUpload(operation, submission, previous, player)).isEqualTo(issued);
        assertThat(rows()).isOne();
    }

    private UUID previousTask() {
        UUID previousDay = randomUUID();
        UUID previousTask = randomUUID();
        jdbc.update("""
            insert into challenge_days(id, challenge_id, day_number, opens_at, deadline_at)
            select ?, challenge_id, 1, opens_at - interval '1 day', opens_at
            from challenge_days where challenge_id = ? and day_number = 2
            """, previousDay, challenge);
        jdbc.update("""
            insert into challenge_tasks(id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                        exercise_snapshot, target_snapshot)
            select ?, ?, 1, exercise_id, variation_id, target_value, exercise_snapshot, target_snapshot
            from challenge_tasks where id = ?
            """, previousTask, previousDay, task);
        initializeProgress(previousTask);
        return previousTask;
    }

    @Test
    void expiresAtDeadlineAndRollsBackBothChangesWhenEliminationFails() {
        now.set(DEADLINE.minusNanos(1));
        deadlines.expireMissedTasks();
        assertThat(progress(player)).isEqualTo("NOT_STARTED/ACTIVE");
        now.set(DEADLINE);
        jdbc.execute("alter table challenge_participants add constraint no_failure check (status <> 'ELIMINATED')");
        try {
            assertThatThrownBy(deadlines::expireMissedTasks).hasRootCauseInstanceOf(PSQLException.class);
        } finally {
            jdbc.execute("alter table challenge_participants drop constraint no_failure");
        }
        assertThat(progress(player)).isEqualTo("NOT_STARTED/ACTIVE");
        deadlines.expireMissedTasks();
        assertThat(progress(player)).isEqualTo("FAILED/ELIMINATED");
        assertThat(progress(other)).isEqualTo("FAILED/ELIMINATED");
        assertThat(call(one, operation, submission, task, player).outcome()).isEqualTo(TASK_DEADLINE_PASSED);
        deadlines.expireMissedTasks();
        assertThat(jdbc.queryForList("select version from challenge_participants", Long.class)).containsExactly(1L, 1L);
        assertThat(rows()).isZero();
    }

    @Test
    void deadlineOnAnotherInstanceSkipsIssuingParticipantAndDoesNotFailDelayedVerification() throws Exception {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<ProofAuthorizationResult> request = locks.blockInserts(task, () -> {
                Future<ProofAuthorizationResult> pending = executor.submit(() -> insert(one, operation, submission, player));
                awaitBlockedQueries(1);
                now.set(DEADLINE);
                deadlines.expireMissedTasks();
                assertThat(progress(other)).isEqualTo("FAILED/ELIMINATED");
                return pending;
            });
            assertThat(request.get(10, SECONDS).outcome()).isEqualTo(AUTHORIZED);
        }
        now.set(DEADLINE.plusSeconds(3601));
        deadlines.expireMissedTasks();
        assertThat(progress(player)).isEqualTo("UNDER_REVIEW/ACTIVE");
        assertThat(rows()).isOne();
    }

    private String progress(UUID userId) {
        return jdbc.queryForObject("""
            select s.status || '/' || p.status from participant_task_states s
            join challenge_participants p on p.id=s.participant_id
            where p.user_id=? and s.task_id=?
            """, String.class, userId, task);
    }

    /** Оба игрока прошли проверку повтора, прежде чем PostgreSQL разрешит любой INSERT. */
    @ParameterizedTest
    @ValueSource(strings = {"operation", "submission", "independent"})
    void concurrentPlayersCanInsertInParallelAndRecoverUniqueConflict(String shared) throws Exception {
        UUID otherOperation = shared.equals("operation") ? operation : randomUUID();
        UUID otherSubmission = shared.equals("submission") ? submission : randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var requests = locks.blockInserts(task, () -> {
                var a = executor.submit(() -> insert(one, operation, submission, player));
                var b = executor.submit(() -> insert(two, otherOperation, otherSubmission, other));
                awaitBlockedQueries(2);
                return List.of(a, b);
            });
            var a = requests.getFirst().get(10, SECONDS);
            var b = requests.getLast().get(10, SECONDS);
            if (shared.equals("independent")) {
                assertThat(List.of(a.outcome(), b.outcome())).containsExactly(AUTHORIZED, AUTHORIZED);
                assertThat(rows()).isEqualTo(2);
            } else {
                assertThat(List.of(a.outcome(), b.outcome())).containsExactlyInAnyOrder(AUTHORIZED, OPERATION_ID_CONFLICT);
                assertThat(rows()).isOne();
            }
        }
    }

    /** Первый запрос ждёт INSERT, второй — освобождения строки участника после commit первого. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void serializesCommandsForTheSameParticipantAcrossDeadline(boolean sameCommand) throws Exception {
        Instant checked = DEADLINE.minusMillis(50);
        now.set(checked);
        UUID nextOperation = sameCommand ? operation : randomUUID();
        UUID nextSubmission = sameCommand ? submission : randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var requests = locks.blockInserts(task, () -> {
                var a = executor.submit(() -> insert(one, operation, submission, player));
                awaitBlockedQueries(1);
                var b = executor.submit(() -> call(two, nextOperation, nextSubmission, task, player));
                awaitBlockedQueries(2);
                now.set(DEADLINE.plusMillis(10));
                return List.of(a, b);
            });
            var a = requests.getFirst().get(10, SECONDS);
            var b = requests.getLast().get(10, SECONDS);
            assertThat(a.outcome()).isEqualTo(AUTHORIZED);
            assertThat(instant(a.authorization().orElseThrow().getUploadStartedAt())).isEqualTo(checked);
            if (sameCommand) {
                assertThat(b).isEqualTo(a);
            } else {
                assertThat(b.outcome()).isEqualTo(UPLOAD_ALREADY_STARTED);
            }
            assertThat(rows()).isOne();
        }
    }

    private void awaitBlockedQueries(int count) {
        await().pollInSameThread().atMost(10, SECONDS).until(() -> jdbc.queryForObject("""
            select count(distinct pid) from pg_locks
            where not granted and cardinality(pg_blocking_pids(pid)) > 0
            """, Integer.class) == count);
    }

    private ProofAuthorizationResult insert(ProofAuthorizationService service, UUID operationId,
                                            UUID submissionId, UUID userId) {
        return invoke(service, operationId, submissionId, task, userId, true);
    }

    private ProofAuthorizationResult call(ProofAuthorizationService service, UUID operationId,
                                          UUID submissionId, UUID taskId, UUID userId) {
        return invoke(service, operationId, submissionId, taskId, userId, false);
    }

    private ProofAuthorizationResult invoke(ProofAuthorizationService service, UUID operationId,
                                            UUID submissionId, UUID taskId, UUID userId, boolean expectInsert) {
        List<String> sql = new ArrayList<>();
        CommitFaultDriver.preparedStatements.set(sql);
        ProofAuthorizationResult response;
        try {
            response = service.beginProofUpload(operationId, submissionId, taskId, userId);
        } finally {
            CommitFaultDriver.preparedStatements.remove();
        }
        assertThat(response.authorization().isPresent()).isEqualTo(response.outcome() == AUTHORIZED);
        List<String> commands = sql.stream().map(String::stripLeading)
            .map(query -> query.split("\\s+", 2)[0].toLowerCase(Locale.ROOT)).toList();
        if (expectInsert && response.outcome() == OPERATION_ID_CONFLICT) {
            assertThat(commands).containsExactly("select", "select", "select", "update", "insert", "select", "select");
        } else if (expectInsert) {
            assertThat(response.outcome()).isEqualTo(AUTHORIZED);
            assertThat(commands).containsExactly("select", "select", "select", "update", "insert");
        } else if (response.outcome() == TASK_NOT_FOUND) {
            assertThat(commands).containsExactly("select");
        } else if (response.outcome() == TASK_UNAVAILABLE || response.outcome() == TASK_DEADLINE_PASSED) {
            assertThat(commands).containsExactly("select", "select", "select");
        } else {
            assertThat(commands).containsExactly("select", "select");
        }
        return response;
    }

    private int rows() {
        return jdbc.queryForObject("select count(*) from challenge_proof_authorizations", Integer.class);
    }

    private static Instant instant(Timestamp value) {
        return Instant.ofEpochSecond(value.getSeconds(), value.getNanos());
    }
}
