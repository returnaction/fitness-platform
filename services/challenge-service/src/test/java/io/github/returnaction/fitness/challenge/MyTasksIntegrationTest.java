package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult;
import io.github.returnaction.fitness.challenge.access.dto.TaskAccessResult.Outcome;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.discovery.dto.ParticipantProfile;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantStatus;
import io.github.returnaction.fitness.challenge.proof.dto.ProofAuthorizationResult;
import io.github.returnaction.fitness.challenge.proof.service.ProofAuthorizationService;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.shared.grpc.SecureGrpcServer;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

import static java.time.temporal.ChronoUnit.DAYS;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.TASK_UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyList;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest
class MyTasksIntegrationTest extends ChallengeHttpTestSupport {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
        .withUrlParam("currentSchema", "public,pg_catalog")
        .withInitScript("acceptance/my-tasks-clock.sql");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        configureDatabase(registry, POSTGRES);
    }

    @MockitoBean SecureGrpcServer secureGrpcServer;
    @MockitoBean Clock clock;
    @MockitoBean ExerciseCatalogClient catalog;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean AccountsProfileClient profiles;
    @Autowired JdbcClient jdbc;
    @Autowired ChallengeStartService starts;
    @Autowired ChallengeTaskAccessService challengeTaskAccessService;
    @Autowired ProofAuthorizationService proofAuthorizationService;

    final UUID anya = UUID.randomUUID();
    final UUID borya = UUID.randomUUID();
    final UUID vera = UUID.randomUUID();
    final UUID duelJoinKey = UUID.randomUUID();
    private static final Instant DUEL_START = Instant.parse("2026-12-10T16:05:00Z");
    private static final Instant GROUP_START = Instant.parse("2026-12-11T16:05:00Z");
    private static final Instant SHARED_DEADLINE = Instant.parse("2026-12-12T16:05:00Z");
    private static final Instant GROUP_DEADLINE = Instant.parse("2026-12-13T16:05:00Z");

    @BeforeEach
    void preparePublication() {
        setProgramTime(DUEL_START.minusSeconds(7200));
        when(catalog.getCatalog(anyString())).thenReturn(MyTasksProgramFixture.catalog());
        when(coins.reserve(any(), any(), any(), eq(100L))).thenAnswer(call ->
            ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(call.getArgument(0).toString())
                .setHoldId(UUID.randomUUID().toString()).setOutcome(ReserveOutcome.RESERVED).build());
        when(profiles.fetchParticipantProfiles(anyList(), anyString(), any())).thenAnswer(call -> {
            List<UUID> members = call.getArgument(0);
            return members.stream().map(id -> new ParticipantProfile(id, UUID.randomUUID(), "Player")).toList();
        });
    }

    private void setTime(Instant now) {
        when(clock.instant()).thenReturn(now);
    }

    private void setProgramTime(Instant now) {
        jdbc.sql("update my_tasks_test_clock set instant = cast(? as timestamptz)").param(now.toString()).update();
        setTime(now);
    }

    private UUID publish(UUID author, CreateChallengeRequest program) throws Exception {
        var result = mvc().perform(post("/api/v1/challenges")
                .header("Authorization", bearer(author)).header("Idempotency-Key", UUID.randomUUID())
                .contentType("application/json").content(mapper.writeValueAsBytes(program)))
            .andExpect(status().isCreated()).andReturn().getResponse();
        return UUID.fromString(mapper.readTree(result.getContentAsByteArray()).get("challengeId").asString());
    }

    private JsonNode join(UUID player, UUID challenge, UUID key) throws Exception {
        var result = mvc().perform(post("/api/v1/challenges/{id}/joins", challenge)
                .header("Authorization", bearer(player)).header("Idempotency-Key", key))
            .andExpect(status().isOk()).andExpect(jsonPath("$.participationStatus").value("JOINED"))
            .andReturn().getResponse();
        return mapper.readTree(result.getContentAsByteArray());
    }

    record Programs(UUID duel, UUID group) {}

    private Programs recruit(Instant actualDuelStart) throws Exception {
        UUID duel = publish(anya, MyTasksProgramFixture.duel());
        UUID group = publish(borya, MyTasksProgramFixture.group(GROUP_START.minusSeconds(300)));
        setProgramTime(actualDuelStart);
        join(borya, duel, duelJoinKey);
        join(vera, group, UUID.randomUUID());
        join(UUID.randomUUID(), group, UUID.randomUUID());
        startFirstDayUploads(duel, anya);
        startFirstDayUploads(duel, borya);
        return new Programs(duel, group);
    }

    /** Для сценариев 028 с переходом на второй день игрок вовремя начал все передачи первого. */
    private void startFirstDayUploads(UUID challengeId, UUID player) throws Exception {
        for (JsonNode task : card(player, challengeId).at("/days/0/tasks")) {
            UUID id = UUID.fromString(task.get("taskId").asString());
            assertThat(proofAuthorizationService.beginProofUpload(UUID.randomUUID(), UUID.randomUUID(), id, player)
                .authorization()).isPresent();
        }
    }

    private Programs startBoth(Instant actualDuelStart) throws Exception {
        Programs programs = recruit(actualDuelStart);
        setProgramTime(GROUP_START);
        starts.startOrCancelChallenge(programs.group());
        startFirstDayUploads(programs.group(), borya);
        startFirstDayUploads(programs.group(), vera);
        setTime(GROUP_START.plusSeconds(55 * 60));
        return programs;
    }

    private JsonNode myTasks(UUID player) throws Exception {
        return discoveryPage(player, "/me/tasks");
    }

    @Test
    void missedDeadlineBlocksNextDayBeforeSchedulerWithoutBreakingCommittedUploadReplay() throws Exception {
        Programs programs = recruit(DUEL_START);
        setProgramTime(GROUP_START);
        starts.startOrCancelChallenge(programs.group());
        JsonNode program = card(borya, programs.group());
        UUID firstTask = UUID.fromString(program.at("/days/0/tasks/0/taskId").asString());
        UUID nextTask = UUID.fromString(program.at("/days/1/tasks/0/taskId").asString());
        UUID operation = UUID.randomUUID();
        UUID submission = UUID.randomUUID();
        setTime(SHARED_DEADLINE.minusNanos(1));
        ProofAuthorizationResult issued = proofAuthorizationService.beginProofUpload(operation, submission, firstTask, borya);
        assertThat(issued.authorization()).isPresent();
        assertThat(currentDay(myTasks(borya), programs.group()).at("/tasks").size()).isEqualTo(2);
        assertThat(checkAccess(borya, nextTask, SHARED_DEADLINE))
            .contains(new TaskAccessResult(Outcome.UNAVAILABLE, SHARED_DEADLINE, null, null));
        assertEmpty(myTasks(borya), SHARED_DEADLINE);
        assertThat(proofAuthorizationService.beginProofUpload(UUID.randomUUID(), UUID.randomUUID(), nextTask, borya)
            .outcome()).isEqualTo(TASK_UNAVAILABLE);
        assertThat(proofAuthorizationService.beginProofUpload(operation, submission, firstTask, borya)).isEqualTo(issued);
        assertThat(jdbc.sql("""
            select status from challenge_participants where challenge_id=? and user_id=?
            """).param(programs.group()).param(borya).query(String.class).single()).isEqualTo("ACTIVE");
    }

    @Test
    void checksPublishedTaskForItsParticipantAcrossDayBoundary() throws Exception {
        Programs programs = startBoth(DUEL_START);
        JsonNode day = card(borya, programs.group()).at("/days/1");
        UUID taskId = UUID.fromString(day.at("/tasks/0/taskId").asString());
        Instant opensAt = SHARED_DEADLINE;
        Instant deadlineAt = GROUP_DEADLINE;

        assertThat(checkAccess(borya, taskId, opensAt.minusNanos(1)))
            .contains(new TaskAccessResult(Outcome.UNAVAILABLE, opensAt.minusNanos(1), null, null));
        assertThat(checkAccess(anya, taskId, opensAt)).isEmpty();
        assertThat(checkAccess(vera, taskId, opensAt))
            .contains(new TaskAccessResult(Outcome.ALLOWED, opensAt, deadlineAt, programs.group()));
        assertThat(checkAccess(borya, UUID.randomUUID(), opensAt)).isEmpty();
        assertThat(currentDay(myTasks(borya), programs.group()).at("/tasks/0/taskId").asString())
            .isEqualTo(taskId.toString());
        for (Instant now : List.of(opensAt, deadlineAt.minusNanos(1))) {
            assertThat(checkAccess(borya, taskId, now))
                .contains(new TaskAccessResult(Outcome.ALLOWED, now, deadlineAt, programs.group()));
        }
        for (Instant now : List.of(deadlineAt, deadlineAt.plusNanos(1))) {
            assertThat(checkAccess(borya, taskId, now))
                .contains(new TaskAccessResult(Outcome.DEADLINE_PASSED, now, null, null));
        }
    }

    @Test
    void refusesUnscheduledTaskBeforeAndAfterGroupCancellation() throws Exception {
        UUID challengeId = publish(borya, MyTasksProgramFixture.group(GROUP_START.minusSeconds(300)));
        UUID taskId = UUID.fromString(card(borya, challengeId).at("/days/0/tasks/0/taskId").asString());
        Instant beforeStart = GROUP_START.minusSeconds(600);
        assertThat(checkAccess(borya, taskId, beforeStart))
            .contains(new TaskAccessResult(Outcome.UNAVAILABLE, beforeStart, null, null));

        setProgramTime(GROUP_START);
        starts.startOrCancelChallenge(challengeId);
        assertThat(group(discoveryPage(borya, "/me"), challengeId).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(checkAccess(borya, taskId, GROUP_START))
            .contains(new TaskAccessResult(Outcome.UNAVAILABLE, GROUP_START, null, null));
    }

    /** Измеряет только проверку допуска, после завершения подготовки данных. */
    private Optional<TaskAccessResult> checkAccess(UUID userId, UUID taskId, Instant now) {
        setTime(now);
        List<String> sql = new ArrayList<>();
        Optional<TaskAccessResult> decision;
        CommitFaultDriver.preparedStatements.set(sql);
        try {
            decision = challengeTaskAccessService.checkTaskAccess(userId, taskId);
        } finally {
            CommitFaultDriver.preparedStatements.remove();
        }
        assertThat(sql).hasSize(1);
        assertThat(sql.getFirst()).startsWithIgnoringCase("select ")
            .contains("challenge_tasks", "challenge_days", "challenges", "challenge_participants")
            .doesNotContain("exercise_snapshot", "target_snapshot", "for update");
        return decision;
    }

    private JsonNode card(UUID player, UUID challenge) throws Exception {
        return discoveryPage(player, "/" + challenge);
    }

    private static JsonNode group(JsonNode response, UUID id) {
        return response.get("items").valueStream()
            .filter(item -> item.get("challengeId").asString().equals(id.toString())).findFirst()
            .orElseThrow(() -> new AssertionError("Нет ожидаемого турнира " + id));
    }

    private static JsonNode currentDay(JsonNode response, UUID id) {
        return group(response, id).get("currentDay");
    }

    private static void assertEmpty(JsonNode response, Instant now) {
        assertThat(response.propertyNames()).containsExactlyInAnyOrder("serverTime", "items");
        assertThat(Instant.parse(response.get("serverTime").asString())).isEqualTo(now);
        assertThat(response.get("items").isArray()).isTrue();
        assertThat(response.get("items").size()).isZero();
    }

    @Test
    void b03KeepsSeparatePublishedTasksForTheSameVariation() throws Exception {
        Programs p = startBoth(DUEL_START);
        JsonNode response = myTasks(borya);
        JsonNode duel = currentDay(response, p.duel()).at("/tasks/0");
        JsonNode group = currentDay(response, p.group()).at("/tasks/0");
        assertThat(duel).isEqualTo(card(borya, p.duel()).at("/days/1/tasks/0"));
        assertThat(group).isEqualTo(card(borya, p.group()).at("/days/0/tasks/0"));
        for (JsonNode task : List.of(duel, group)) {
            assertThat(task.get("exerciseId").asInt()).isEqualTo(2);
            assertThat(task.get("variationId").asInt()).isEqualTo(4);
        }
        assertThat(duel.get("taskId")).isNotEqualTo(group.get("taskId"));
        assertThat(duel.at("/target/value").asInt()).isEqualTo(20);
        assertThat(group.at("/target/value").asInt()).isEqualTo(10);
    }

    @Test
    void b04HidesTasksWhileCreatorIsWaitingForOpponent() throws Exception {
        UUID duel = publish(anya, MyTasksProgramFixture.duel());
        JsonNode membership = group(discoveryPage(anya, "/me"), duel);
        assertThat(membership.get("status").asString()).isEqualTo("OPEN");
        assertThat(membership.get("participationStatus").asString()).isEqualTo("JOINED");
        assertEmpty(myTasks(anya), DUEL_START.minusSeconds(7200));
    }

    @Test
    void b05HidesCancelledGroupAfterInsufficientRecruitment() throws Exception {
        UUID group = publish(borya, MyTasksProgramFixture.group(GROUP_START.minusSeconds(300)));
        join(vera, group, UUID.randomUUID());
        setProgramTime(GROUP_START);
        starts.startOrCancelChallenge(group);
        assertThat(group(discoveryPage(borya, "/me"), group).get("status").asString()).isEqualTo("CANCELLED");
        assertEmpty(myTasks(borya), GROUP_START);
    }

    @Test
    void b06SharesPublishedDuelTaskBetweenCreatorAndOpponent() throws Exception {
        Programs p = startBoth(DUEL_START);
        JsonNode author = myTasks(anya);
        assertThat(author.get("items").size()).isOne();
        JsonNode expected = card(anya, p.duel()).at("/days/1/tasks/0/taskId");
        for (JsonNode response : List.of(author, myTasks(borya))) {
            JsonNode tasks = currentDay(response, p.duel()).get("tasks");
            assertThat(tasks.size()).isOne();
            assertThat(tasks.at("/0/taskId")).isEqualTo(expected);
        }
    }

    @Test
    void b07OpensGroupAtActualScheduledDecision() throws Exception {
        Programs p = recruit(DUEL_START);
        setTime(GROUP_START.minusSeconds(180));
        JsonNode before = myTasks(borya);
        assertThat(before.get("items").size()).isOne();
        assertThat(before.at("/items/0/challengeId").asString()).isEqualTo(p.duel().toString());
        setProgramTime(GROUP_START);
        starts.startOrCancelChallenge(p.group());
        JsonNode response = myTasks(borya);
        assertThat(response.get("items").size()).isEqualTo(2);
        JsonNode day = currentDay(response, p.group());
        assertThat(day.get("dayNumber").asInt()).isOne();
        assertThat(Instant.parse(day.get("opensAt").asString())).isEqualTo(GROUP_START);
        assertThat(Instant.parse(day.get("deadlineAt").asString())).isEqualTo(GROUP_START.plus(1, DAYS));
    }

    @Test
    void b08ReplayedJoinKeepsOneActiveTask() throws Exception {
        UUID duel = publish(anya, MyTasksProgramFixture.duel());
        setProgramTime(DUEL_START);
        JsonNode first = join(borya, duel, duelJoinKey);
        assertThat(join(borya, duel, duelJoinKey)).isEqualTo(first);
        assertThat(group(discoveryPage(borya, "/me"), duel).get("participationStatus").asString()).isEqualTo("ACTIVE");
        JsonNode response = myTasks(borya);
        assertThat(response.get("items").size()).isOne();
        assertThat(currentDay(response, duel).get("tasks").size()).isOne();
    }

    @Test
    void b09KeepsBothProgramsUntilTheSharedDeadline() throws Exception {
        Programs p = startBoth(DUEL_START);
        for (Instant now : List.of(Instant.parse("2026-12-12T07:00:00Z"),
                SHARED_DEADLINE.minusNanos(1000), SHARED_DEADLINE.minusNanos(100))) {
            setTime(now);
            JsonNode response = myTasks(borya);
            assertCurrentIntervals(response, now);
            assertThat(response.get("items").size()).isEqualTo(2);
            JsonNode day = currentDay(response, p.group());
            assertThat(day.get("dayNumber").asInt()).isOne();
            assertThat(day.get("tasks").valueStream().map(task -> task.at("/target/value").asInt()).toList())
                .containsExactly(10, 60);
            JsonNode duel = currentDay(response, p.duel());
            assertThat(duel.get("dayNumber").asInt()).isEqualTo(2);
            assertThat(duel.at("/tasks/0/target/value").asInt()).isEqualTo(20);
            for (JsonNode lastDay : List.of(duel, day)) {
                assertThat(Instant.parse(lastDay.get("deadlineAt").asString())).isEqualTo(SHARED_DEADLINE);
            }
        }
    }

    private static void assertCurrentIntervals(JsonNode response, Instant expectedTime) {
        Instant serverTime = Instant.parse(response.get("serverTime").asString());
        assertThat(serverTime).isEqualTo(expectedTime);
        for (JsonNode item : response.get("items")) {
            JsonNode day = item.get("currentDay");
            assertThat(Instant.parse(day.get("opensAt").asString())).isBeforeOrEqualTo(serverTime);
            assertThat(Instant.parse(day.get("deadlineAt").asString())).isAfter(serverTime);
        }
    }

    @Test
    void b10ExcludesExpiredDayAtExactDeadline() throws Exception {
        Programs p = startBoth(DUEL_START);
        JsonNode nextTask = card(borya, p.group()).at("/days/1/tasks/0");
        setTime(SHARED_DEADLINE.minusNanos(100));
        JsonNode before = myTasks(borya);
        assertThat(before.get("items").size()).isEqualTo(2);
        assertThat(currentDay(before, p.duel()).get("dayNumber").asInt()).isEqualTo(2);
        assertThat(currentDay(before, p.group()).get("dayNumber").asInt()).isOne();
        assertThat(currentDay(before, p.group()).get("tasks").valueStream().map(task -> task.get("taskId")).toList())
            .doesNotContain(nextTask.get("taskId"));

        setTime(SHARED_DEADLINE);
        JsonNode response = myTasks(borya);
        assertCurrentIntervals(response, SHARED_DEADLINE);
        assertThat(response.get("items").size()).isOne();
        JsonNode day = currentDay(response, p.group());
        assertThat(Instant.parse(day.get("opensAt").asString())).isEqualTo(SHARED_DEADLINE);
        assertThat(Instant.parse(day.get("deadlineAt").asString())).isEqualTo(GROUP_DEADLINE);
        assertThat(day.get("dayNumber").asInt()).isEqualTo(2);
        assertThat(day.get("tasks").size()).isOne();
        assertThat(day.at("/tasks/0/taskId")).isEqualTo(nextTask.get("taskId"));
        assertThat(day.at("/tasks/0/target/value").asInt()).isEqualTo(15);
    }

    @Test
    void b11ReturnsEmptyAtFinalDeadline() throws Exception {
        Programs p = startBoth(DUEL_START);
        setTime(GROUP_DEADLINE.minusNanos(1000));
        JsonNode last = myTasks(borya);
        assertThat(last.get("items").size()).isOne();
        assertThat(currentDay(last, p.group()).get("dayNumber").asInt()).isEqualTo(2);
        setTime(GROUP_DEADLINE);
        assertEmpty(myTasks(borya), GROUP_DEADLINE);
    }

    @Test
    void b12ReturnsOnlyAuthenticatedPlayersTasks() throws Exception {
        Programs p = startBoth(DUEL_START);
        JsonNode otherCard = card(vera, p.duel());
        assertThat(otherCard.get("status").asString()).isEqualTo("ACTIVE");
        JsonNode response = myTasks(vera);
        assertThat(response.get("items").size()).isOne();
        JsonNode tasks = currentDay(response, p.group()).get("tasks");
        assertThat(tasks.size()).isEqualTo(2);
        assertThat(tasks).isEqualTo(card(vera, p.group()).at("/days/0/tasks"));
        assertThat(tasks.valueStream().map(task -> task.get("taskId")).toList())
            .doesNotContain(otherCard.at("/days/1/tasks/0/taskId"));
    }

    @ParameterizedTest
    @EnumSource(ChallengeParticipantStatus.class)
    void filtersEachMembershipIndependently(ChallengeParticipantStatus participation) throws Exception {
        Programs programs = startBoth(DUEL_START);
        UUID duelTask = UUID.fromString(card(borya, programs.duel()).at("/days/1/tasks/0/taskId").asString());
        // Меняем только участие Бори в дуэли. Задания группы остаются доступны.
        int updated = jdbc.sql("""
            update challenge_participants set status = ?
             where challenge_id = ? and user_id = ?
            """).param(participation.name()).param(programs.duel()).param(borya).update();
        assertThat(updated).isOne();

        boolean duelVisible = switch (participation) {
            case ACTIVE, AWAITING_DECISION -> true;
            case JOINED, ELIMINATED, WINNER, COMPLETED -> false;
        };
        List<UUID> expected = duelVisible
            ? List.of(programs.duel(), programs.group())
            : List.of(programs.group());
        List<UUID> actual = myTasks(borya).get("items").valueStream()
            .map(item -> UUID.fromString(item.get("challengeId").asString()))
            .toList();
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
        Instant now = GROUP_START.plusSeconds(55 * 60);
        TaskAccessResult decision = duelVisible
            ? new TaskAccessResult(Outcome.ALLOWED, now, SHARED_DEADLINE, programs.duel())
            : new TaskAccessResult(Outcome.UNAVAILABLE, now, null, null);
        assertThat(checkAccess(borya, duelTask, now)).contains(decision);
    }

    @Test
    void reportsDatabaseFailureAndReadsTasksAfterRecovery() throws Exception {
        Programs p = startBoth(DUEL_START);
        String token = bearer(borya);
        CommitFaultDriver.fault.set(CommitFaultDriver.Fault.OFFLINE);
        try {
            mvc().perform(get("/api/v1/challenges/me/tasks").header("Authorization", token))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error.code").value("service_unavailable"))
                .andExpect(jsonPath("$.error.message").isNotEmpty()).andExpect(jsonPath("$.error.requestId").isNotEmpty())
                .andExpect(jsonPath("$.items").doesNotExist());
        } finally {
            CommitFaultDriver.fault.remove();
        }
        JsonNode response = myTasks(borya);
        assertThat(response.get("items").size()).isEqualTo(2);
        assertThat(currentDay(response, p.group()).get("tasks").size()).isEqualTo(2);
    }

    @Test
    void b16ExecutesOneSelectThroughSerialization() throws Exception {
        Programs p = startBoth(DUEL_START);
        // Подготовка завершена отдельными транзакциями. GET откроет новый контекст JPA.
        var sql = new ArrayList<String>();
        JsonNode response;
        CommitFaultDriver.preparedStatements.set(sql);
        try {
            response = myTasks(borya);
        } finally {
            CommitFaultDriver.preparedStatements.remove();
        }
        assertThat(sql).hasSize(1);
        assertThat(sql.getFirst())
            .startsWithIgnoringCase("select ")
            .containsIgnoringCase("challenge_tasks");
        assertThat(response.propertyNames()).containsExactlyInAnyOrder("serverTime", "items");
        assertThat(response.get("serverTime").asString()).isEqualTo(GROUP_START.plusSeconds(55 * 60).toString());
        assertThat(response.get("items").size()).isEqualTo(2);
        assertGroup(response, p.duel(), MyTasksProgramFixture.DUEL_TITLE, 2, 1);
        assertGroup(response, p.group(), MyTasksProgramFixture.GROUP_TITLE, 1, 2);
    }

    private void assertGroup(JsonNode response, UUID id, String title, int dayNumber, int taskCount) {
        JsonNode item = group(response, id);
        assertThat(item.propertyNames()).containsExactlyInAnyOrder("challengeId", "title", "currentDay");
        assertThat(item.get("title").asString()).isEqualTo(title);
        JsonNode day = item.get("currentDay");
        assertThat(day.propertyNames()).containsExactlyInAnyOrder("dayNumber", "opensAt", "deadlineAt", "tasks");
        assertThat(day.get("dayNumber").asInt()).isEqualTo(dayNumber);
        assertThat(day.get("tasks").size()).isEqualTo(taskCount);
        assertThat(Instant.parse(day.get("opensAt").asString())).isEqualTo(GROUP_START);
        assertThat(Instant.parse(day.get("deadlineAt").asString())).isEqualTo(GROUP_START.plus(1, DAYS));
    }

    @Test
    void b17ReadsPublishedTargetSnapshot() throws Exception {
        Programs p = startBoth(DUEL_START);
        Map<UUID, JsonNode> snapshots = new HashMap<>();
        var stored = jdbc.sql("""
            select t.id, t.exercise_snapshot ->> 'instructions' as instructions, t.target_snapshot::text as target
              from challenge_tasks t join challenge_days d on d.id = t.challenge_day_id
             where (d.challenge_id = ? and d.day_number = 2) or (d.challenge_id = ? and d.day_number = 1)
            """).param(p.duel()).param(p.group()).query().listOfRows();
        for (var row : stored) {
            snapshots.put((UUID) row.get("id"), mapper.createObjectNode()
                .put("instructions", (String) row.get("instructions"))
                .set("target", mapper.readTree((String) row.get("target"))));
        }
        assertThat(snapshots).hasSize(3);
        clearInvocations(catalog);
        JsonNode response = myTasks(borya);
        for (JsonNode item : response.get("items")) {
            for (JsonNode task : item.at("/currentDay/tasks")) {
                JsonNode saved = snapshots.remove(UUID.fromString(task.get("taskId").asString()));
                assertThat(saved).isNotNull();
                assertThat(task.get("instructions")).isEqualTo(saved.get("instructions"));
                assertThat(task.get("target")).isEqualTo(saved.get("target"));
            }
        }
        assertThat(snapshots).isEmpty();
        assertThat(currentDay(response, p.group()).at("/tasks/1/target"))
            .isEqualTo(mapper.readTree("""
                {"metric":"DURATION","value":60,"unit":"SECOND"}
                """));
        verifyNoInteractions(catalog);
    }

    @Test
    void b18PreservesPublicCardTaskJson() throws Exception {
        Programs p = startBoth(DUEL_START);
        JsonNode published = card(borya, p.group()).at("/days/0/tasks/1");
        assertThat(published.propertyNames()).containsExactlyInAnyOrder("taskId", "position", "exerciseId",
            "variationId", "exerciseName", "variationName", "description", "instructions", "target");
        assertThat(published.get("target").propertyNames()).containsExactlyInAnyOrder("metric", "value", "unit");
        assertThat(published.get("position").asInt()).isEqualTo(2);
        assertThat(published.get("exerciseId").asInt()).isEqualTo(6);
        assertThat(published.get("variationId").asInt()).isEqualTo(12);
        assertThat(published.get("exerciseName").asString()).isEqualTo("Plank");
        assertThat(published.get("variationName").asString()).isEqualTo("Forearm");
        assertThat(published.get("description").asString()).isEqualTo("Standard forearm plank.");
        JsonNode personal = currentDay(myTasks(borya), p.group()).get("tasks").valueStream()
            .filter(task -> task.get("taskId").equals(published.get("taskId"))).findFirst().orElseThrow();
        assertThat(personal).isEqualTo(published);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void b19OrdersByDeadlineThenPostgresUuidThenPosition(int hoursEarlier) throws Exception {
        Programs p = startBoth(DUEL_START.minusSeconds(hoursEarlier * 3600L));
        List<UUID> expected = hoursEarlier == 0
            ? jdbc.sql("select id from challenges where id in (?, ?) order by id")
                .param(p.duel()).param(p.group()).query(UUID.class).list()
            : List.of(p.duel(), p.group());
        JsonNode response = myTasks(borya);
        assertThat(response.get("items").valueStream().map(item -> UUID.fromString(item.get("challengeId").asString())).toList())
            .isEqualTo(expected);
        assertThat(currentDay(response, p.group()).get("tasks").valueStream().map(task -> task.get("position").asInt()).toList())
            .containsExactly(1, 2);
    }
}
