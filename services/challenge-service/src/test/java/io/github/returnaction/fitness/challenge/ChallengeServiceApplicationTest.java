package io.github.returnaction.fitness.challenge;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.PublicationResult;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogForbiddenException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnauthenticatedException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnavailableException;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeCreationOperationRepository;
import io.github.returnaction.fitness.challenge.publication.service.*;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.publication.worker.PublicationRecoveryWorker;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome;
import io.grpc.Status;
import jakarta.persistence.EntityManager;
import jakarta.servlet.Filter;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.assertj.core.api.Assertions;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.OngoingStubbing;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChallengeServiceApplicationTest {

    @MockitoBean
    private CoinReservationClient coinReservationClient;

    @MockitoBean
    private AccountsProfileClient profiles;

    @MockitoBean
    private ExerciseCatalogClient catalog;

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void commitsOneSnapshotBeforeReservation(@Autowired ChallengePublicationService publication,
                                            @Autowired ChallengeCreationOperationRepository operations,
                                            CapturedOutput output) throws Exception {
        UUID creator = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        String token = "test-bearer-" + UUID.randomUUID();
        ExerciseCatalogResponse.Variation variation =
            new ExerciseCatalogResponse.Variation((short) 7, "V", "Variant", "Description", "Instructions", 1, 20, 1);
        ExerciseCatalogResponse.Exercise exercise =
            new ExerciseCatalogResponse.Exercise((short) 3, "E", "Exercise", "Base", "REPETITIONS", (short) 7, List.of(variation));
        ExerciseCatalogResponse response =
            new ExerciseCatalogResponse(List.of(new ExerciseCatalogResponse.Category((short) 1, "C", "Category", List.of(exercise))));
        CyclicBarrier concurrent = new CyclicBarrier(2);
        when(catalog.getCatalog(token)).thenAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            concurrent.await(10, TimeUnit.SECONDS);
            return response;
        });
        CreateChallengeRequest.Task task = new CreateChallengeRequest.Task(1, (short) 3, (short) 7, "REPETITIONS", 10L);
        CreateChallengeRequest request = new CreateChallengeRequest("Group", null, ChallengeMode.GROUP,
            ChallengeVisibility.PUBLIC, 10L, new CreateChallengeRequest.Participants(2, 3),
            new CreateChallengeRequest.Start(ChallengeStartMode.WHEN_FULL, null, new CreateChallengeRequest.Extension(0, null)),
            List.of(new CreateChallengeRequest.Day(1, List.of(task)), new CreateChallengeRequest.Day(2, List.of(task))));
        when(coinReservationClient.reserve(any(), eq(creator), any(), eq(10L))).thenAnswer(call -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            ChallengeCreationOperationEntity committed = operations.findByCreatorAndKey(creator, key).orElseThrow();
            assertThat(committed.getId()).isEqualTo((UUID) call.getArgument(0));
            assertThat(committed.getPublicationPayload()).contains("Instructions");
            throw Status.UNAVAILABLE.asRuntimeException();
        });
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<PublicationResult> first = pool.submit(() -> publication.publish(creator, key, request, token));
            Future<PublicationResult> second = pool.submit(() -> publication.publish(creator, key, request, token));
            PublicationResult a = first.get(20, TimeUnit.SECONDS);
            PublicationResult b = second.get(20, TimeUnit.SECONDS);
            ChallengeCreationOperationEntity stored = operations.findByCreatorAndKey(creator, key).orElseThrow();
            assertThat(a).isEqualTo(b).isEqualTo(
                io.github.returnaction.fitness.challenge.publication.dto.PendingChallengeResponse.from(stored.getId()));
            assertThat(stored.getState()).isEqualTo(ChallengeCreationOperationState.PENDING_RESERVE);
            assertThat(stored.getPublicationPayload()).contains("Instructions", "REP", "Variant").doesNotContain(token);
            verify(catalog, times(2)).getCatalog(token);
            verify(coinReservationClient).reserve(stored.getId(), creator, stored.getChallengeId(), 10L);
            assertThat(output.getAll()).doesNotContain(token);
        }
    }

    @Test
    void concurrentDifferentProgramsKeepOnlyWinningPayload(@Autowired PublicationRequestFingerprint fingerprints)
            throws Exception {
        UUID creator = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        Instant start = Instant.now().plusSeconds(120);
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<PublicationPayload> programs = List.of(samplePayload(start), samplePayload(start.plusSeconds(60)));
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> attempts = programs.stream().map(payload -> pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                try {
                    PublicationTransactionService.Registration prepared =
                        transactions.savePublicationRequest(creator, key, fingerprints.calculate(payload.program()), payload);
                    assertThat(prepared.createdByThisRequest()).isTrue();
                    return true;
                } catch (io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException conflict) {
                    return false;
                }
            })).toList();
            boolean firstWon = attempts.getFirst().get(20, TimeUnit.SECONDS);
            assertThat(attempts.getLast().get(20, TimeUnit.SECONDS)).isNotEqualTo(firstWon);
            PublicationPayload winner = programs.get(firstWon ? 0 : 1);
            ChallengeCreationOperationEntity saved = operations.findByCreatorAndKey(creator, key).orElseThrow();
            assertThat(saved.getRequestFingerprint()).containsExactly(fingerprints.calculate(winner.program()));
            assertThat(mapper.readValue(saved.getPublicationPayload(), PublicationPayload.class)).isEqualTo(winner);
        }
    }

    private static PublicationPayload samplePayload(Instant start) {
        TaskSnapshot variation = new TaskSnapshot(1,
            (short) 3, (short) 7, "Burpee", "Standard", "Description", "Instructions",
            new TaskSnapshot.Target("REPETITIONS", 10, "REP"));
        CreateChallengeRequest.Task task = new CreateChallengeRequest.Task(1, (short) 3, (short) 7, "REPETITIONS", 10L);
        CreateChallengeRequest request = new CreateChallengeRequest("Group", null, ChallengeMode.GROUP,
            ChallengeVisibility.PUBLIC, 10L,
            new CreateChallengeRequest.Participants(2, 3), new CreateChallengeRequest.Start(ChallengeStartMode.AT_SCHEDULE,
            start, new CreateChallengeRequest.Extension(0, null)), List.of(new CreateChallengeRequest.Day(1, List.of(task))));
        return new PublicationPayload(1, request, List.of(List.of(variation)));
    }

    @Autowired private PublicationTransactionService transactions;
    @Autowired private ChallengePublicationService publication;
    @Autowired private ObjectMapper mapper;
    @Autowired private ChallengeCreationOperationRepository operations;

    private ChallengeCreationOperationEntity prepare(Instant start) {
        return transactions.savePublicationRequest(UUID.randomUUID(), UUID.randomUUID(), new byte[32],
            samplePayload(start)).operation();
    }

    @ParameterizedTest
    @ValueSource(strings = {"RESERVED", "INSUFFICIENT_FUNDS", "UNAVAILABLE"})
    void appliesReserveOutcome(String outcome) {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(120));
        UUID hold = UUID.randomUUID();
        OngoingStubbing<ReserveCoinsForParticipationResponse> stub =
            when(coinReservationClient.reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10));
        if (outcome.equals("UNAVAILABLE")) {
            stub.thenThrow(Status.UNAVAILABLE.asRuntimeException());
        } else {
            ReserveCoinsForParticipationResponse.Builder response = ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(op.getId().toString()).setOutcome(
                    ReserveOutcome.valueOf(outcome));
            if (outcome.equals("RESERVED")) {
                response.setHoldId(hold.toString());
            }
            stub.thenReturn(response.build());
        }
        publication.resumePublication(op.getId());
        ChallengeCreationOperationEntity saved = operations.findById(op.getId()).orElseThrow();
        switch (outcome) {
            case "UNAVAILABLE" -> {
                assertThat(saved.getState()).isEqualTo(ChallengeCreationOperationState.PENDING_RESERVE);
                assertThat(saved.getAttemptCount()).isOne();
                assertThat(saved.getNextAttemptAt()).isAfter(saved.getUpdatedAt());
            }
            case "RESERVED" -> assertThat(saved.getHoldId()).isEqualTo(hold);
            default -> {
                assertThat(saved.getState()).isEqualTo(ChallengeCreationOperationState.FAILED);
                assertThat(saved.getFailureCode()).isEqualTo("insufficient_coins");
            }
        }
    }

    @Test
    void finalizesReservedProgramOnce(@Autowired JdbcClient jdbc) {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(120));
        transactions.confirmReservation(op.getId(), UUID.randomUUID());
        transactions.finalizeReservedPublication(op.getId());
        transactions.finalizeReservedPublication(op.getId());
        assertThat(operations.findById(op.getId()).orElseThrow().getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
        Map<String, Object> joined = jdbc.sql("""
            SELECT c.status, p.status AS participation, p.join_sequence, p.user_id, d.day_number, t.position,
                   c.version AS challenge_version, p.version AS participant_version,
                   t.exercise_snapshot->>'instructions' AS instructions, t.target_snapshot->>'unit' AS unit
              FROM challenges c JOIN challenge_participants p ON p.challenge_id=c.id
              JOIN challenge_days d ON d.challenge_id=c.id JOIN challenge_tasks t ON t.challenge_day_id=d.id
             WHERE c.id=?
            """).param(op.getChallengeId()).query().singleRow();
        assertThat(joined).containsEntry("status", "OPEN").containsEntry("participation", "JOINED")
            .containsEntry("challenge_version", 0L).containsEntry("participant_version", 0L)
            .containsEntry("user_id", op.getCreatorUserId()).containsEntry("join_sequence", 1L)
            .containsEntry("instructions", "Instructions").containsEntry("unit", "REP");
    }

    @Test
    void retriesExpiredPublicationReleaseWithDurableId(@Autowired JdbcClient jdbc) {
        ChallengeCreationOperationEntity op = prepare(Instant.EPOCH);
        UUID hold = UUID.randomUUID();
        transactions.confirmReservation(op.getId(), hold);
        transactions.finalizeReservedPublication(op.getId());
        ChallengeCreationOperationEntity releasing = operations.findById(op.getId()).orElseThrow();
        assertThat(releasing.getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
        UUID command = releasing.getReleaseOperationId();
        ReleaseReason reason = ReleaseReason.JOIN_NOT_CONFIRMED;
        ReleaseReservedCoinsResponse response = ReleaseReservedCoinsResponse.newBuilder()
            .setReleaseOperationId(command.toString()).setHoldId(hold.toString())
            .setOutcome(ReleaseOutcome.RELEASED).build();
        when(coinReservationClient.release(command, hold, op.getChallengeId(), reason))
            .thenThrow(Status.DEADLINE_EXCEEDED.asRuntimeException()).thenReturn(response);
        publication.resumePublication(op.getId());
        assertThat(operations.findById(op.getId()).orElseThrow().getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
        jdbc.sql("UPDATE challenge_creation_operations SET next_attempt_at=now() WHERE id=?").param(op.getId()).update();
        publication.resumePublication(op.getId());
        ChallengeCreationOperationEntity failed = operations.findById(op.getId()).orElseThrow();
        assertThat(failed.getState()).isEqualTo(ChallengeCreationOperationState.FAILED);
        assertThat(failed.getFailureCode()).isEqualTo("scheduled_start_passed");
        assertThat(jdbc.sql("SELECT count(*) FROM challenges WHERE id=?").param(op.getChallengeId()).query(Long.class).single()).isZero();
        verify(coinReservationClient, times(2)).release(command, hold, op.getChallengeId(), reason);
    }

    @Test
    void stopsReleaseOnHoldMismatch() {
        ChallengeCreationOperationEntity op = prepare(Instant.EPOCH);
        transactions.confirmReservation(op.getId(), UUID.randomUUID());
        transactions.finalizeReservedPublication(op.getId());
        when(coinReservationClient.release(any(), any(), any(), any()))
            .thenThrow(Status.FAILED_PRECONDITION.withDescription("hold_challenge_mismatch").asRuntimeException());
        publication.resumePublication(op.getId());
        publication.resumePublication(op.getId());
        ChallengeCreationOperationEntity saved = operations.findById(op.getId()).orElseThrow();
        assertThat(saved.getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
        assertThat(saved.getReviewReason()).isEqualTo("hold_challenge_mismatch");
        assertThat(saved.getNextAttemptAt()).isNull();
        assertThat(saved.getFailureCode()).isEqualTo("scheduled_start_passed");
        verify(coinReservationClient).release(any(), any(), any(), any());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void recoveryUsesPersistedRetrySchedule(
            @Autowired PublicationRecoveryWorker worker,
            @Autowired JdbcClient jdbc, CapturedOutput output) {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(120));
        jdbc.sql("UPDATE challenge_creation_operations SET created_at=now()-interval '6 minutes' WHERE id=?")
            .param(op.getId()).update();
        when(coinReservationClient.reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10))
            .thenThrow(Status.UNAVAILABLE.asRuntimeException());
        for (int delay : new int[]{5,15,30,60,60}) {
            worker.recover();
            ChallengeCreationOperationEntity stored = operations.findById(op.getId()).orElseThrow();
            assertThat(stored.getNextAttemptAt()).isEqualTo(stored.getUpdatedAt().plusSeconds(delay));
            assertThat(operations.dueOperations()).doesNotContain(op.getId());
            jdbc.sql("UPDATE challenge_creation_operations SET next_attempt_at=now() WHERE id=?").param(op.getId()).update();
        }
        assertThat(output.getAll()).contains("Publication pending for five minutes: operation=" + op.getId());
        verify(coinReservationClient, times(5)).reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10);
    }

    @Test
    void replacementWorkerResumesCommittedReservation() {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(120));
        transactions.confirmReservation(op.getId(), UUID.randomUUID());
        try (AnnotationConfigApplicationContext replacement = new AnnotationConfigApplicationContext()) {
            replacement.setParent(web);
            replacement.register(ChallengePublicationService.class, PublicationRecoveryWorker.class);
            replacement.refresh();
            replacement.getBean(PublicationRecoveryWorker.class).recover();
        }
        assertThat(operations.findById(op.getId()).orElseThrow().getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
    }

    @Autowired private WebApplicationContext web;
    @Autowired @Qualifier("springSecurityFilterChain") private Filter security;

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(web)
            .addFilters(new RequestIdFilter(), security).build();
    }

    private String bearer(UUID author) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
            new JWTClaimsSet.Builder().subject(author.toString()).build());
        jwt.sign(new MACSigner(new byte[32]));
        return "Bearer " + jwt.serialize();
    }

    @Test
    @Transactional
    void discoveryFiltersBeforePagingAndUsesCurrentMembershipAndDeadline(
            @Autowired DataSource database, @Autowired JdbcClient jdbc) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("discovery/groups.sql")).execute(database);
        UUID author = UUID.fromString("00000000-0000-0000-0000-000000000100");
        UUID viewer = UUID.fromString("00000000-0000-0000-0000-000000000200");
        assertEmptyPage(discoveryPage(author, ""));

        JsonNode first = discoveryPage(viewer, "?limit=20");
        String cursor = first.get("nextCursor").asString();
        assertThat(cursor).isEqualTo(new UUID(0, 23).toString());
        assertThat(first.get("items").size()).isEqualTo(20);
        assertThat(first.get("items").get(0)).isEqualTo(mapper.readTree("""
            {"challengeId":"00000000-0000-0000-0000-000000000004","title":"One free place","mode":"GROUP",
              "stakeAmount":10,"joined":1,"maxParticipants":2,"startMode":"WHEN_FULL","scheduledAt":null}
            """));

        jdbc.sql("UPDATE challenges SET status = 'CANCELLED' WHERE title = 'Closes between pages'").update();
        String continuation = "?limit=20&cursor=" + cursor;
        JsonNode last = discoveryPage(viewer, continuation);
        assertThat(last.get("items").size()).isEqualTo(1);
        JsonNode unlimited = last.get("items").get(0);
        assertThat(unlimited.get("challengeId").asString()).isEqualTo(new UUID(0, 25).toString());
        assertThat(unlimited.get("joined").asInt()).isEqualTo(2);
        assertThat(unlimited.get("maxParticipants").isNull()).isTrue();
        assertThat(unlimited.get("startMode").asString()).isEqualTo("AT_SCHEDULE");
        assertThat(Instant.parse(unlimited.get("scheduledAt").asString())).isNotNull();
        assertThat(last.get("nextCursor").isNull()).isTrue();

        // PostgreSQL keeps now() fixed throughout this transaction, including synchronous MVC requests.
        jdbc.sql("UPDATE challenges SET scheduled_start_at = now() WHERE title = 'Unlimited'").update();
        assertEmptyPage(discoveryPage(viewer, continuation));
    }

    private JsonNode discoveryPage(UUID player, String query) throws Exception {
        var response = mvc().perform(MockMvcRequestBuilders.get("/api/v1/challenges" + query)
                .header("Authorization", bearer(player)))
            .andExpect(status().isOk()).andReturn().getResponse();
        return mapper.readTree(response.getContentAsString());
    }

    @Test
    @Transactional
    void discoveryDefaultsToTwentyAndAcceptsLimitOneHundred(@Autowired JdbcClient jdbc) throws Exception {
        jdbc.sql("""
            INSERT INTO challenges (id, creator_user_id, title, mode, stake_amount, min_participants,
                                    max_participants, duration_days, start_mode, extension_max_count)
            SELECT gen_random_uuid(), gen_random_uuid(), 'Group ' || n, 'GROUP', 10, 2, 2, 1, 'WHEN_FULL', 0
            FROM generate_series(1, 21) AS n
            """).update();
        jdbc.sql("""
            INSERT INTO challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
            SELECT gen_random_uuid(), id, creator_user_id, now(), 1 FROM challenges
            """).update();
        UUID viewer = UUID.randomUUID();
        JsonNode first = discoveryPage(viewer, "");
        assertThat(first.get("items").size()).isEqualTo(20);
        assertThat(discoveryPage(viewer, "?cursor=")).isEqualTo(first);
        assertThat(discoveryPage(viewer, "?cursor=1-1-1-1-1"))
            .isEqualTo(discoveryPage(viewer, "?cursor=00000001-0001-0001-0001-000000000001"));
        assertThat(first.get("nextCursor")).isEqualTo(first.get("items").get(19).get("challengeId"));
        assertThat(discoveryPage(viewer, "?limit=&userId=1")).isEqualTo(first);
        assertThat(discoveryPage(viewer, "?limit=20&limit=21").get("items").size()).isEqualTo(20);
        JsonNode all = discoveryPage(viewer, "?limit=100");
        assertThat(all.get("items").size()).isEqualTo(21);
        assertThat(all.get("nextCursor").isNull()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 19, 20, 100, 101})
    void bothListsEnforcePageSize(int limit) throws Exception {
        for (String path : List.of("/api/v1/challenges", "/api/v1/challenges/me")) {
            var response = mvc().perform(MockMvcRequestBuilders.get(path).param("limit", String.valueOf(limit))
                    .header("Authorization", bearer(UUID.randomUUID())));
            if (limit >= 20 && limit <= 100) {
                response.andExpect(status().isOk());
            } else {
                response.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"));
            }
        }
    }

    @Test
    void returnsEmptyTasksForPlayerWithoutChallenges() throws Exception {
        Instant now = Instant.parse("2026-12-11T17:00:00Z");
        when(clock.instant()).thenReturn(now);

        JsonNode response = discoveryPage(UUID.randomUUID(), "/me/tasks");

        assertThat(response.get("items").isArray()).isTrue();
        assertThat(response.get("items").size()).isZero();
        assertThat(Instant.parse(response.get("serverTime").asString())).isEqualTo(now);
    }

    @Test
    void requiresAuthenticationForMyTasks() throws Exception {
        mvc().perform(MockMvcRequestBuilders.get("/api/v1/challenges/me/tasks"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void reportsDatabaseFailureAndReadsTasksAfterRecovery() throws Exception {
        UUID player = UUID.randomUUID();
        String token = bearer(player);
        CommitFaultDriver.fault.set(CommitFaultDriver.Fault.OFFLINE);
        try {
            mvc().perform(MockMvcRequestBuilders.get("/api/v1/challenges/me/tasks")
                    .header("Authorization", token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("service_unavailable"));
        } finally {
            CommitFaultDriver.fault.remove();
        }

        JsonNode response = discoveryPage(player, "/me/tasks");
        assertThat(response.get("items").size()).isZero();
    }

    private static void assertEmptyPage(JsonNode page) {
        assertThat(page.get("items").isArray()).isTrue();
        assertThat(page.get("items").size()).isZero();
        assertThat(page.get("nextCursor").isNull()).isTrue();
    }

    @Test
    @Transactional
    void personalPagesUseMembershipAndKeepTheFullRoster(@Autowired DataSource database,
                                                         @Autowired JdbcClient jdbc) throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("discovery/groups.sql")).execute(database);
        UUID author = UUID.fromString("00000000-0000-0000-0000-000000000100");
        UUID member = UUID.fromString("00000000-0000-0000-0000-000000000200");
        jdbc.sql("UPDATE challenges SET mode='HEAD_TO_HEAD', max_participants=2 WHERE title='Already joined'").update();
        jdbc.sql("UPDATE challenges SET scheduled_start_at=now() WHERE title='Unlimited'").update();

        // Первая строка второй страницы — отменённый турнир с одной ставкой автора.
        UUID cancelled = new UUID(0, 22);
        jdbc.sql("""
            UPDATE challenges SET start_mode='AT_SCHEDULE', scheduled_start_at=now(), status='CANCELLED',
                cancellation_reason='INSUFFICIENT_PARTICIPANTS' WHERE id=?
            """).param(cancelled).update();
        jdbc.sql("""
            UPDATE challenge_participants SET refund_status='PENDING', refund_operation_id=gen_random_uuid(),
                refund_next_attempt_at=now() WHERE challenge_id=?
            """).param(cancelled).update();

        JsonNode first = discoveryPage(author, "/me");
        assertThat(first.get("items").size()).isEqualTo(20);
        JsonNode duel = first.get("items").get(0);
        assertThat(duel.get("mode").asString()).isEqualTo("HEAD_TO_HEAD");
        assertThat(duel.get("isCreator").asBoolean()).isTrue();
        assertThat(duel.get("joined").asInt()).isEqualTo(2);
        assertThat(first.get("nextCursor")).isEqualTo(first.get("items").get(19).get("challengeId"));
        JsonNode last = discoveryPage(author, "/me?cursor=" + first.get("nextCursor").asString());
        assertThat(last.get("items").size()).isEqualTo(4);
        JsonNode cancelledRow = last.get("items").get(0);
        assertThat(cancelledRow.get("challengeId").asString()).isEqualTo(cancelled.toString());
        assertThat(cancelledRow.get("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelledRow.get("myRefundStatus").asString()).isEqualTo("PENDING");
        assertThat(last.get("items").get(3).get("maxParticipants").isNull()).isTrue();
        assertThat(last.get("nextCursor").isNull()).isTrue();

        JsonNode joined = discoveryPage(member, "/me").get("items");
        assertThat(joined.size()).isOne();
        assertThat(joined.get(0).get("challengeId")).isEqualTo(duel.get("challengeId"));
        assertThat(joined.get(0).get("isCreator").asBoolean()).isFalse();
        assertThat(joined.get(0).get("participationStatus").asString()).isEqualTo("JOINED");
        assertEmptyPage(discoveryPage(UUID.randomUUID(), "/me"));
        jdbc.sql("UPDATE challenge_join_operations SET status='FAILED', failure_code='insufficient_coins'").update();
        assertThat(discoveryPage(member, "/me").get("items")).isEqualTo(joined);

        jdbc.sql("UPDATE challenges SET status='ACTIVE' WHERE title='Unlimited'").update();
        jdbc.sql("""
            UPDATE challenge_participants SET status=CASE WHEN user_id=? THEN 'ACTIVE' ELSE 'ELIMINATED' END
            WHERE challenge_id=?
            """).param(author).param(new UUID(0, 25)).update();
        UUID eliminated = jdbc.sql("SELECT user_id FROM challenge_participants WHERE challenge_id=? AND status='ELIMINATED'")
            .param(new UUID(0, 25)).query(UUID.class).single();
        String unlimitedPage = "/me?cursor=" + new UUID(0, 24);
        assertThat(discoveryPage(author, unlimitedPage).get("items").get(0).get("participationStatus").asString())
            .isEqualTo("ACTIVE");
        JsonNode eliminatedRow = discoveryPage(eliminated, "/me").get("items").get(0);
        assertThat(eliminatedRow.get("participationStatus").asString()).isEqualTo("ELIMINATED");
        assertThat(eliminatedRow.get("joined").asInt()).isEqualTo(2);
        jdbc.sql("UPDATE challenges SET status='FINISHED' WHERE title='Unlimited'").update();
        assertEmptyPage(discoveryPage(author, unlimitedPage));
        assertEmptyPage(discoveryPage(eliminated, "/me"));
    }

    @Test
    void personalListRequiresAuthenticationAndReportsDatabaseFailure() throws Exception {
        String path = "/api/v1/challenges/me";
        mvc().perform(MockMvcRequestBuilders.get(path)).andExpect(status().isUnauthorized());
        CommitFaultDriver.fault.set(CommitFaultDriver.Fault.OFFLINE);
        try {
            mvc().perform(MockMvcRequestBuilders.get(path).header("Authorization", bearer(UUID.randomUUID())))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error.code").value("service_unavailable"));
        } finally {
            CommitFaultDriver.fault.remove();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"limit=0", "limit=101", "limit=x", "cursor=invalid"})
    void discoveryRejectsInvalidPage(String query) throws Exception {
        mvc().perform(MockMvcRequestBuilders.get("/api/v1/challenges?" + query)
                .header("Authorization", bearer(UUID.randomUUID())))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void publicationPostReturnsCommittedOrPending(boolean available) throws Exception {
        stubExerciseCatalog();
        UUID author = UUID.randomUUID();
        when(coinReservationClient.reserve(any(), eq(author), any(), eq(10L))).thenAnswer(call -> {
            if (!available) {
                throw Status.UNAVAILABLE.asRuntimeException();
            }
            return ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(call.getArgument(0).toString()).setHoldId(UUID.randomUUID().toString())
                .setOutcome(ReserveOutcome.RESERVED).build();
        });
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/api/v1/challenges")
            .header("Authorization", bearer(author)).header("Idempotency-Key", "1-1-1-1-1")
            .contentType("application/json");
        Instant start = Instant.now().plusSeconds(120);
        String program = mapper.writeValueAsString(samplePayload(start).program());
        MockMvc mvc = mvc();
        int expected = available ? 201 : 202;
        MockHttpServletResponse first = mvc.perform(request.content(program)).andReturn().getResponse();
        assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(expected);
        when(clock.instant()).thenReturn(start.plusSeconds(1));
        MockHttpServletResponse replay = mvc.perform(request.content(program)).andReturn().getResponse();
        assertThat(replay.getStatus()).isEqualTo(expected);
        assertThat(replay.getContentAsString()).isEqualTo(first.getContentAsString());
        assertThat(mvc.perform(request.content(program.replace("Group", "Changed"))).andReturn().getResponse().getStatus()).isEqualTo(409);
        mvc.perform(request.content(program.replace("GROUP", "UNKNOWN"))).andExpect(status().isConflict());
        mvc.perform(request.content(program.replace("\"targetValue\":10", "\"targetValue\":0"))).andExpect(status().isConflict());
        verify(catalog).getCatalog(anyString());
        verify(coinReservationClient).reserve(any(), eq(author), any(), eq(10L));
    }

    private void stubExerciseCatalog() {
        ExerciseCatalogResponse.Variation variation =
            new ExerciseCatalogResponse.Variation((short) 7, "V", "Variant", "Description", "Instructions", 1, 20, 1);
        ExerciseCatalogResponse.Exercise exercise =
            new ExerciseCatalogResponse.Exercise((short) 3, "E", "Exercise", "Base", "REPETITIONS", (short) 7, List.of(variation));
        when(catalog.getCatalog(anyString())).thenReturn(new ExerciseCatalogResponse(List.of(
            new ExerciseCatalogResponse.Category((short) 1, "C", "Category", List.of(exercise)))));
    }

    @Test
    void postReturnsPublicationCompletedByRecoveryWhileCoinsReplyWasDelayed(
            @Autowired PublicationRecoveryWorker worker, @Autowired JdbcClient jdbc) throws Exception {
        stubExerciseCatalog();
        UUID author = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID hold = UUID.randomUUID();
        CountDownLatch firstReserve = new CountDownLatch(1);
        CountDownLatch deliverReply = new CountDownLatch(1);
        when(coinReservationClient.reserve(any(), eq(author), any(), eq(10L))).thenAnswer(call -> {
            firstReserve.countDown();
            assertThat(deliverReply.await(15, TimeUnit.SECONDS)).isTrue();
            throw Status.DEADLINE_EXCEEDED.asRuntimeException();
        }).thenAnswer(call -> ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(call.getArgument(0).toString()).setHoldId(hold.toString())
            .setOutcome(ReserveOutcome.RESERVED).build());

        MockHttpServletRequestBuilder post = post("/api/v1/challenges").header("Authorization", bearer(author))
            .header("Idempotency-Key", key).contentType("application/json")
            .content(mapper.writeValueAsString(samplePayload(Instant.now().plusSeconds(120)).program()));
        MockMvc mvc = mvc();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<MockHttpServletResponse> response = pool.submit(() -> mvc.perform(post).andReturn().getResponse());
            try {
                assertThat(firstReserve.await(10, TimeUnit.SECONDS)).isTrue();
                ChallengeCreationOperationEntity stored = operations.findByCreatorAndKey(author, key).orElseThrow();
                jdbc.sql("UPDATE challenge_creation_operations SET next_attempt_at=now() WHERE id=?")
                    .param(stored.getId()).update();
                worker.recover();
                worker.recover();
                ChallengeCreationOperationEntity completed = operations.findById(stored.getId()).orElseThrow();
                assertThat(completed.getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
                assertThat(completed.getHoldId()).isEqualTo(hold);
                verify(coinReservationClient, times(2)).reserve(stored.getId(), author, stored.getChallengeId(), 10);
            } finally {
                deliverReply.countDown();
            }
            MockHttpServletResponse replayed = response.get(10, TimeUnit.SECONDS);
            assertThat(replayed.getStatus()).isEqualTo(201);
            assertThat(mapper.readTree(replayed.getContentAsString()).get("challengeId").asString())
                .isEqualTo(operations.findByCreatorAndKey(author, key).orElseThrow().getChallengeId().toString());
        }
    }

    @Test
    void servesOwnerStatusAndHidesOtherOperations() throws Exception {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(120));
        String path = "/api/v1/challenge-operations/";
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.get(path + op.getId())
            .header("Authorization", bearer(op.getCreatorUserId()));
        MockMvc mvc = mvc();
        mvc.perform(request).andExpect(MockMvcResultMatchers.jsonPath("$.status").value("PENDING"));
        transactions.confirmReservation(op.getId(), UUID.randomUUID());
        transactions.finalizeReservedPublication(op.getId());
        mvc.perform(MockMvcRequestBuilders.get(path + op.getId().toString().toUpperCase(Locale.ROOT))
                .header("Authorization", bearer(op.getCreatorUserId())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.result.challengeId").value(op.getChallengeId().toString()));
        ChallengeCreationOperationEntity failed = prepare(Instant.now().plusSeconds(120));
        transactions.rejectInsufficientFunds(failed.getId());
        MockHttpServletRequestBuilder failure = MockMvcRequestBuilders.get(path + failed.getId())
            .header("Authorization", bearer(failed.getCreatorUserId()));
        mvc.perform(failure).andExpect(MockMvcResultMatchers.status().isOk())
            .andExpect(MockMvcResultMatchers.jsonPath("$.error.code").value("insufficient_coins"));
        mvc.perform(MockMvcRequestBuilders.get(path + "invalid-uuid")
                .header("Authorization", bearer(op.getCreatorUserId())))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"))
            .andExpect(result -> assertThat(result.getResolvedException()).isInstanceOf(MethodArgumentTypeMismatchException.class));
        String previous = null;
        UUID requestId = UUID.randomUUID();
        for (UUID id : List.of(op.getId(), UUID.randomUUID())) {
            MockHttpServletRequestBuilder foreign = MockMvcRequestBuilders.get(path + id)
                .header("Authorization", bearer(UUID.randomUUID())).header("X-Request-Id", requestId.toString());
            MockHttpServletResponse result = mvc.perform(foreign).andReturn().getResponse();
            assertThat(result.getStatus()).isEqualTo(404);
            if (previous != null) assertThat(result.getContentAsString()).isEqualTo(previous);
            previous = result.getContentAsString();
        }
    }

    @ParameterizedTest
    @CsvSource({"AFTER_COMMIT,false", "BEFORE_COMMIT,false", "BEFORE_COMMIT,true"})
    void recoversUnknownCommit(CommitFaultDriver.Fault failure, boolean expire,
                               @Autowired JdbcClient jdbc) {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(expire ? 4 : 120));
        UUID hold = UUID.randomUUID();
        transactions.confirmReservation(op.getId(), hold);
        try {
            CommitFaultDriver.fault.set(failure);
            Assertions.assertThatThrownBy(() -> transactions.finalizeReservedPublication(op.getId()))
                .isInstanceOf(RuntimeException.class);
            assertThat(CommitFaultDriver.fault.get()).isEqualTo(CommitFaultDriver.Fault.OFFLINE);
            Assertions.assertThatThrownBy(() -> publication.resumePublication(op.getId()))
                .isInstanceOf(RuntimeException.class);
            verifyNoInteractions(coinReservationClient);
        } finally {
            CommitFaultDriver.fault.remove();
        }
        ChallengeCreationOperationState state = operations.findById(op.getId()).orElseThrow().getState();
        assertThat(state).isEqualTo(failure == CommitFaultDriver.Fault.AFTER_COMMIT
            ? ChallengeCreationOperationState.SUCCEEDED : ChallengeCreationOperationState.RESERVED);
        String query = "SELECT count(*) FROM challenges WHERE id=?";
        assertThat(jdbc.sql(query).param(op.getChallengeId()).query(Long.class).single())
            .isEqualTo(state == ChallengeCreationOperationState.SUCCEEDED ? 1L : 0L);
        if (expire) {
            Awaitility.await().atMost(Duration.ofSeconds(8))
                .until(() -> Instant.now().isAfter(mapper.readValue(op.getPublicationPayload(), PublicationPayload.class).program().start().scheduledAt()));
        }
        publication.resumePublication(op.getId());
        ChallengeCreationOperationEntity recovered = operations.findById(op.getId()).orElseThrow();
        if (expire) {
            assertThat(recovered.getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
            when(coinReservationClient.release(eq(recovered.getReleaseOperationId()), eq(hold), eq(op.getChallengeId()), any()))
                .thenReturn(ReleaseReservedCoinsResponse.newBuilder()
                    .setReleaseOperationId(recovered.getReleaseOperationId().toString()).setHoldId(hold.toString())
                    .setOutcome(ReleaseOutcome.RELEASED).build());
            publication.resumePublication(op.getId());
            assertThat(operations.findById(op.getId()).orElseThrow().getFailureCode()).isEqualTo("scheduled_start_passed");
        } else {
            assertThat(recovered.getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
            verifyNoInteractions(coinReservationClient);
        }
        assertThat(jdbc.sql(query).param(op.getChallengeId()).query(Long.class).single()).isEqualTo(expire ? 0L : 1L);
    }

    @MockitoBean private Clock clock;
    @BeforeEach
    void resetPublicationFixtures(@Autowired JdbcClient jdbc) {
        jdbc.sql("""
            TRUNCATE challenge_tasks, challenge_days, challenge_participants, challenge_join_operations,
                     challenges, challenge_creation_operations
            """).update();
        when(clock.instant()).thenAnswer(call -> Instant.now());
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 503})
    void catalogFailureLeavesNoOperationOrReservation(int status) throws Exception {
        RuntimeException failure = switch (status) {
            case 401 -> new CatalogUnauthenticatedException();
            case 403 -> new CatalogForbiddenException();
            default -> new CatalogUnavailableException();
        };
        UUID author = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        String bearer = bearer(author);
        when(catalog.getCatalog(bearer.substring(7))).thenThrow(failure);
        MockHttpServletRequestBuilder req = post("/api/v1/challenges")
            .header("Authorization", bearer).header("Idempotency-Key", key)
            .contentType("application/json").content(mapper.writeValueAsString(samplePayload(Instant.now().plusSeconds(120)).program()));
        mvc().perform(req).andExpect(status().is(status));
        assertThat(operations.findByCreatorAndKey(author, key)).isEmpty();
        verifyNoInteractions(coinReservationClient);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 1})
    void checksStartAtFinalization(int offset) {
        Instant start = Instant.parse("2030-01-02T03:04:05Z");
        ChallengeCreationOperationEntity op = prepare(start);
        transactions.confirmReservation(op.getId(), UUID.randomUUID());
        when(clock.instant()).thenReturn(start.plusSeconds(offset));
        transactions.finalizeReservedPublication(op.getId());
        ChallengeCreationOperationEntity saved = operations.findById(op.getId()).orElseThrow();
        assertThat(saved.getState()).isEqualTo(offset < 0 ? ChallengeCreationOperationState.SUCCEEDED : ChallengeCreationOperationState.RELEASING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"active_hold_exists", "invalid_coins_response", "permission_denied"})
    void excludesPermanentReserveFailuresFromRetries(String reason) {
        ChallengeCreationOperationEntity op = prepare(Instant.now().plusSeconds(120));
        OngoingStubbing<ReserveCoinsForParticipationResponse> reserve =
            when(coinReservationClient.reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10));
        switch (reason) {
            case "active_hold_exists" -> reserve.thenReturn(ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(op.getId().toString()).setOutcome(ReserveOutcome.ACTIVE_HOLD_EXISTS).build());
            case "invalid_coins_response" -> reserve.thenThrow(new InvalidCoinsResponseException());
            default -> reserve.thenThrow(Status.PERMISSION_DENIED.asRuntimeException());
        }
        publication.resumePublication(op.getId());
        publication.resumePublication(op.getId());
        ChallengeCreationOperationEntity saved = operations.findById(op.getId()).orElseThrow();
        assertThat(saved.getReviewReason()).isEqualTo(reason);
        assertThat(saved.getNextAttemptAt()).isNull();
        assertThat(saved.getState()).isEqualTo(ChallengeCreationOperationState.PENDING_RESERVE);
        verify(coinReservationClient).reserve(any(), any(), any(), eq(10L));
        verifyNoMoreInteractions(coinReservationClient);
    }

    @Test
    void reportsInvalidProgramAndMalformedJsonAtHttpBoundary() throws Exception {
        UUID author = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        MockHttpServletRequestBuilder req = post("/api/v1/challenges")
            .header("Authorization", bearer(author)).header("Idempotency-Key", key)
            .contentType("application/json");
        MockMvc mvc = mvc();
        String program = mapper.writeValueAsString(samplePayload(Instant.now().plusSeconds(120)).program());
        mvc.perform(req.content(program.replace("\"targetValue\":10", "\"targetValue\":0")))
            .andExpect(status().is(422)).andExpect(jsonPath("$.error.details[0].field").value("days[0].tasks[0].targetValue"));
        mvc.perform(req.content(program.replace("GROUP", "UNKNOWN")))
            .andExpect(status().is(422)).andExpect(jsonPath("$.error.details[0].field").value("mode"));
        mvc.perform(req.content(program.replace("Z\"", "+03:00\"")))
            .andExpect(status().is(422)).andExpect(jsonPath("$.error.details[0].field").value("start.scheduledAt"));
        mvc.perform(req.content(program.replace("\"targetValue\":10", "\"targetValue\":1.5")))
            .andExpect(status().is(422)).andExpect(jsonPath("$.error.details[0].field").value("days[0].tasks[0].targetValue"));
        mvc.perform(req.content(program.replace(",\"intervalSeconds\":null", "")))
            .andExpect(status().is(422))
            .andExpect(jsonPath("$.error.details[0].field").value("start.extension.intervalSeconds"))
            .andExpect(jsonPath("$.error.details[0].code").value("required"));
        mvc.perform(req.content("{")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/challenges").header("Authorization", bearer(author))
            .header("Idempotency-Key", "invalid-uuid").contentType("application/json").content("{}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"));
        verifyNoInteractions(catalog, coinReservationClient);
        assertThat(operations.findByCreatorAndKey(author, key)).isEmpty();
    }

    @Test
    void replaysReorderedProgramButConflictsOnReassignedPositions(
            @Autowired PublicationRequestFingerprint fingerprint) throws Exception {
        JsonNode original = mapper.valueToTree(samplePayload(Instant.EPOCH).program()).deepCopy();
        ArrayNode days = (ArrayNode) original.get("days");
        ObjectNode firstDay = (ObjectNode) days.get(0);
        ArrayNode tasks = (ArrayNode) firstDay.get("tasks");
        ObjectNode extra = ((ObjectNode) tasks.get(0)).deepCopy();
        extra.put("position", 2).put("exerciseId", 2).put("variationId", 2);
        tasks.add(extra);
        days.add(firstDay.deepCopy().put("dayNumber", 2));
        UUID author = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        transactions.savePublicationRequest(author, key, fingerprint.calculate(mapper.treeToValue(original, CreateChallengeRequest.class)), samplePayload(Instant.now()));
        MockHttpServletRequestBuilder req = post("/api/v1/challenges")
            .header("Authorization", bearer(author)).header("Idempotency-Key", key)
            .contentType("application/json");
        days.add(days.remove(0));
        tasks.add(tasks.remove(0));
        mvc().perform(req.content(mapper.writeValueAsString(original))).andExpect(status().isAccepted());
        ((ObjectNode) tasks.get(0)).put("position", 1);
        ((ObjectNode) tasks.get(1)).put("position", 2);
        mvc().perform(req.content(mapper.writeValueAsString(original))).andExpect(status().isConflict());
        verifyNoInteractions(catalog, coinReservationClient);
    }

    @Test
    void schemaKeepsOnlyPrimaryAndUniqueIndexes(@Autowired JdbcClient jdbc) {
        Map<String, Object> indexes = jdbc.sql("""
            SELECT count(*) AS total, count(c.oid) AS owned FROM pg_index i
            JOIN pg_class t ON t.oid=i.indrelid
            LEFT JOIN pg_constraint c ON c.conindid=i.indexrelid AND c.contype IN ('p','u')
            WHERE t.relname IN ('challenges','challenge_tasks','challenge_days','challenge_participants','challenge_creation_operations')
            """).query().singleRow();
        assertThat(indexes).containsEntry("total", 13L).containsEntry("owned", 13L);
    }

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> CommitFaultDriver.PREFIX + POSTGRES.getJdbcUrl());
        registry.add("spring.datasource.driver-class-name", () -> CommitFaultDriver.class.getName());
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
    }


    @LocalServerPort
    private int port;

    @Test
    @Transactional
    void roundTripsNewPublicationOperation(@Autowired EntityManager entityManager,
                                          @Autowired ChallengeCreationOperationRepository operations) {
        UUID id = UUID.randomUUID();
        UUID author = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        byte[] fingerprint = {1, 2, 3};
        Instant now = Instant.parse("2026-11-30T12:00:00Z");
        entityManager.persist(new ChallengeCreationOperationEntity(id, author, key, fingerprint,
            challenge, "{}", now));
        UUID secondAuthor = UUID.randomUUID();
        UUID secondOperation = UUID.randomUUID();
        entityManager.persist(new ChallengeCreationOperationEntity(secondOperation, secondAuthor, key,
            fingerprint, UUID.randomUUID(), "{}", now));
        entityManager.flush();
        entityManager.clear();

        assertTrue(operations.findByCreatorAndKey(author, UUID.randomUUID()).isEmpty());
        assertEquals(secondOperation, operations.findByCreatorAndKey(secondAuthor, key).orElseThrow().getId());
        ChallengeCreationOperationEntity stored = operations.findByCreatorAndKey(author, key).orElseThrow();
        assertEquals(id, stored.getId());
        assertEquals(author, stored.getCreatorUserId());
        assertEquals(key, stored.getIdempotencyKey());
        assertArrayEquals(fingerprint, stored.getRequestFingerprint());
        assertEquals(challenge, stored.getChallengeId());
        assertEquals("{}", stored.getPublicationPayload());
        assertEquals(ChallengeCreationOperationState.PENDING_RESERVE, stored.getState());
        assertEquals(now, stored.getNextAttemptAt());
        assertEquals(0, stored.getAttemptCount());
        assertEquals(now, stored.getCreatedAt());
        assertEquals(now, stored.getUpdatedAt());
    }

    @Test
    void healthIsAvailableAndOtherRequestsAreDenied() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> health = client.send(request("/actuator/health"),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertNotNull(health.headers().firstValue("X-Request-Id").orElse(null));
            HttpResponse<String> denied = client.send(request("/unknown"), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, denied.statusCode());
            assertNotNull(denied.headers().firstValue("X-Request-Id").orElse(null));
            HttpResponse<String> metrics = client.send(request("/actuator/prometheus"),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("jvm_memory"));
            HttpResponse<String> env = client.send(request("/actuator/env"), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, env.statusCode());
        }
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
    }

    @Test
    void liquibaseCreatesChallengesTable() throws Exception {
        ExecResult result = POSTGRES.execInContainer(
            "psql", "-U", POSTGRES.getUsername(), "-d", POSTGRES.getDatabaseName(),
            "-Atc", "SELECT EXISTS (SELECT FROM pg_tables WHERE schemaname = 'public' AND tablename = 'challenges')"
        );

        assertEquals(0, result.getExitCode(), result.getStderr());
        assertEquals("t", result.getStdout().trim());
    }


}
