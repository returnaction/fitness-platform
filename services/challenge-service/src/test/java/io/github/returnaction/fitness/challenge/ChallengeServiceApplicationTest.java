package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.publication.grpc.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import jakarta.persistence.EntityManager;
import io.github.returnaction.fitness.challenge.publication.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.catalog.ExerciseCatalogResponse;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.entity.*;
import io.github.returnaction.fitness.challenge.publication.service.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.system.CapturedOutput;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChallengeServiceApplicationTest {

    @MockitoBean
    private CoinReservationClient coinReservationClient;

    @MockitoBean
    private ExerciseCatalogClient catalog;

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void commitsOneSnapshotBeforeReservation(@Autowired PublicationPreparationService preparation,
                                            @Autowired ChallengeCreationOperationRepository operations,
                                            CapturedOutput output) throws Exception {
        var creator = UUID.randomUUID();
        var key = UUID.randomUUID();
        var token = "test-bearer-" + UUID.randomUUID();
        var variation = new ExerciseCatalogResponse.Variation((short) 7, "V", "Variant", "Description", "Instructions", 1, 20, 1);
        var exercise = new ExerciseCatalogResponse.Exercise((short) 3, "E", "Exercise", "Base", "REPETITIONS", (short) 7, List.of(variation));
        var response = new ExerciseCatalogResponse(List.of(new ExerciseCatalogResponse.Category((short) 1, "C", "Category", List.of(exercise))));
        var concurrent = new CyclicBarrier(2);
        when(catalog.getCatalog(token)).thenAnswer(call -> {
            concurrent.await(10, TimeUnit.SECONDS);
            return response;
        });
        var task = new CreateChallengeRequest.Task(1, (short) 3, (short) 7, "REPETITIONS", 10L);
        var request = new CreateChallengeRequest("Group", null, ChallengeMode.GROUP, ChallengeVisibility.PUBLIC,
            10L, new CreateChallengeRequest.Participants(2, 3),
            new CreateChallengeRequest.Start(ChallengeStartMode.WHEN_FULL, null, new CreateChallengeRequest.Extension(0, null)),
            List.of(new CreateChallengeRequest.Day(1, List.of(task)), new CreateChallengeRequest.Day(2, List.of(task))));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> preparation.prepare(creator, key, request, token));
            var second = pool.submit(() -> preparation.prepare(creator, key, request, token));
            var a = first.get(20, TimeUnit.SECONDS);
            var b = second.get(20, TimeUnit.SECONDS);
            assertThat(a.created()).isNotEqualTo(b.created());
            var stored = operations.findByCreatorAndKey(creator, key).orElseThrow();
            assertThat(stored.getId()).isEqualTo(a.operation().getId()).isEqualTo(b.operation().getId());
            assertThat(stored.getChallengeId()).isEqualTo(b.operation().getChallengeId());
            assertThat(stored.getState()).isEqualTo(ChallengeCreationOperationState.PENDING_RESERVE);
            assertThat(stored.getPublicationPayload()).contains("Instructions", "REP", "Variant").doesNotContain(token);
            verify(catalog, times(2)).getCatalog(token);
            verifyNoInteractions(coinReservationClient);
            assertThat(output.getAll()).doesNotContain(token);
        }
    }

    private static PublicationPayload samplePayload(Instant start) {
        var variation = new io.github.returnaction.fitness.challenge.publication.catalog.TaskSnapshot(1,
            (short) 3, (short) 7, "Burpee", "Standard", "Description", "Instructions",
            new io.github.returnaction.fitness.challenge.publication.catalog.TaskSnapshot.Target("REPETITIONS", 10, "REP"));
        var task = new CreateChallengeRequest.Task(1, (short) 3, (short) 7, "REPETITIONS", 10L);
        var request = new CreateChallengeRequest("Group", null, ChallengeMode.GROUP, ChallengeVisibility.PUBLIC, 10L,
            new CreateChallengeRequest.Participants(2, 3), new CreateChallengeRequest.Start(ChallengeStartMode.AT_SCHEDULE,
            start, new CreateChallengeRequest.Extension(0, null)), List.of(new CreateChallengeRequest.Day(1, List.of(task))));
        return new PublicationPayload(1, request, List.of(List.of(variation)));
    }

    @Autowired private PublicationTransactionService transactions;
    @Autowired private PublicationProcessor processor;
    @Autowired private tools.jackson.databind.ObjectMapper mapper;
    @Autowired private ChallengeCreationOperationRepository operations;

    private ChallengeCreationOperationEntity prepare(Instant start) {
        return transactions.prepare(UUID.randomUUID(), UUID.randomUUID(), new byte[32],
            mapper.writeValueAsString(samplePayload(start))).operation();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"RESERVED", "INSUFFICIENT_FUNDS", "UNAVAILABLE"})
    void appliesReserveOutcome(String outcome) {
        var op = prepare(Instant.now().plusSeconds(120));
        var hold = UUID.randomUUID();
        var stub = when(coinReservationClient.reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10));
        if (outcome.equals("UNAVAILABLE")) {
            stub.thenThrow(io.grpc.Status.UNAVAILABLE.asRuntimeException());
        } else {
            var response = io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(op.getId().toString()).setOutcome(
                    io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome.valueOf(outcome));
            if (outcome.equals("RESERVED")) {
                response.setHoldId(hold.toString());
            }
            stub.thenReturn(response.build());
        }
        processor.advance(op.getId());
        var saved = operations.findById(op.getId()).orElseThrow();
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
    void finalizesReservedProgramOnce(@Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        var op = prepare(Instant.now().plusSeconds(120));
        transactions.recordReserve(op.getId(), UUID.randomUUID(), false);
        transactions.finalizeReserved(op.getId());
        transactions.finalizeReserved(op.getId());
        assertThat(operations.findById(op.getId()).orElseThrow().getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
        var joined = jdbc.sql("""
            SELECT c.status, p.status AS participation, p.join_sequence, p.user_id, d.day_number, t.position,
                   t.exercise_snapshot->>'instructions' AS instructions, t.target_snapshot->>'unit' AS unit
              FROM challenges c JOIN challenge_participants p ON p.challenge_id=c.id
              JOIN challenge_days d ON d.challenge_id=c.id JOIN challenge_tasks t ON t.challenge_day_id=d.id
             WHERE c.id=?
            """).param(op.getChallengeId()).query().singleRow();
        assertThat(joined).containsEntry("status", "OPEN").containsEntry("participation", "JOINED")
            .containsEntry("user_id", op.getCreatorUserId()).containsEntry("join_sequence", 1L)
            .containsEntry("instructions", "Instructions").containsEntry("unit", "REP");
    }

    @Test
    void retriesExpiredPublicationReleaseWithDurableId(@Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        var op = prepare(Instant.EPOCH);
        var hold = UUID.randomUUID();
        transactions.recordReserve(op.getId(), hold, false);
        transactions.finalizeReserved(op.getId());
        var releasing = operations.findById(op.getId()).orElseThrow();
        assertThat(releasing.getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
        var command = releasing.getReleaseOperationId();
        var reason = io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason.JOIN_NOT_CONFIRMED;
        var response = io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse.newBuilder()
            .setReleaseOperationId(command.toString()).setHoldId(hold.toString())
            .setOutcome(io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome.RELEASED).build();
        when(coinReservationClient.release(command, hold, op.getChallengeId(), reason))
            .thenThrow(io.grpc.Status.DEADLINE_EXCEEDED.asRuntimeException()).thenReturn(response);
        processor.advance(op.getId());
        assertThat(operations.findById(op.getId()).orElseThrow().getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
        jdbc.sql("UPDATE challenge_creation_operations SET next_attempt_at=now() WHERE id=?").param(op.getId()).update();
        processor.advance(op.getId());
        var failed = operations.findById(op.getId()).orElseThrow();
        assertThat(failed.getState()).isEqualTo(ChallengeCreationOperationState.FAILED);
        assertThat(failed.getFailureCode()).isEqualTo("scheduled_start_passed");
        assertThat(jdbc.sql("SELECT count(*) FROM challenges WHERE id=?").param(op.getChallengeId()).query(Long.class).single()).isZero();
        verify(coinReservationClient, times(2)).release(command, hold, op.getChallengeId(), reason);
    }

    @Test
    void stopsReleaseOnHoldMismatch() {
        var op = prepare(Instant.EPOCH);
        transactions.recordReserve(op.getId(), UUID.randomUUID(), false);
        transactions.finalizeReserved(op.getId());
        when(coinReservationClient.release(any(), any(), any(), any()))
            .thenThrow(io.grpc.Status.FAILED_PRECONDITION.withDescription("hold_challenge_mismatch").asRuntimeException());
        processor.advance(op.getId());
        processor.advance(op.getId());
        var saved = operations.findById(op.getId()).orElseThrow();
        assertThat(saved.getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
        assertThat(saved.getReviewReason()).isEqualTo("hold_challenge_mismatch");
        assertThat(saved.getNextAttemptAt()).isNull();
        assertThat(saved.getFailureCode()).isEqualTo("scheduled_start_passed");
        verify(coinReservationClient).release(any(), any(), any(), any());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void recoveryUsesPersistedRetrySchedule(
            @Autowired io.github.returnaction.fitness.challenge.publication.worker.PublicationRecoveryWorker worker,
            @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc, CapturedOutput output) {
        var op = prepare(Instant.now().plusSeconds(120));
        jdbc.sql("UPDATE challenge_creation_operations SET created_at=now()-interval '6 minutes' WHERE id=?")
            .param(op.getId()).update();
        when(coinReservationClient.reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10))
            .thenThrow(io.grpc.Status.UNAVAILABLE.asRuntimeException());
        for (int delay : new int[]{5,15,30,60,60}) {
            worker.recover();
            var stored = operations.findById(op.getId()).orElseThrow();
            assertThat(stored.getNextAttemptAt()).isEqualTo(stored.getUpdatedAt().plusSeconds(delay));
            assertThat(operations.dueOperations()).doesNotContain(op.getId());
            jdbc.sql("UPDATE challenge_creation_operations SET next_attempt_at=now() WHERE id=?").param(op.getId()).update();
        }
        assertThat(output.getAll()).contains("Publication pending for five minutes: operation=" + op.getId());
        verify(coinReservationClient, times(5)).reserve(op.getId(), op.getCreatorUserId(), op.getChallengeId(), 10);
    }

    @Test
    void replacementWorkerResumesCommittedReservation() {
        var op = prepare(Instant.now().plusSeconds(120));
        transactions.recordReserve(op.getId(), UUID.randomUUID(), false);
        try (var replacement = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            replacement.registerBean(ChallengeCreationOperationRepository.class, () -> operations);
            replacement.registerBean(PublicationTransactionService.class, () -> transactions);
            replacement.registerBean(CoinReservationClient.class, () -> coinReservationClient);
            replacement.registerBean(tools.jackson.databind.ObjectMapper.class, () -> mapper);
            replacement.register(PublicationProcessor.class,
                io.github.returnaction.fitness.challenge.publication.worker.PublicationRecoveryWorker.class);
            replacement.refresh();
            replacement.getBean(io.github.returnaction.fitness.challenge.publication.worker.PublicationRecoveryWorker.class).recover();
        }
        assertThat(operations.findById(op.getId()).orElseThrow().getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
    }

    @Autowired private org.springframework.web.context.WebApplicationContext web;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("springSecurityFilterChain") private jakarta.servlet.Filter security;

    private org.springframework.test.web.servlet.MockMvc mvc() {
        return org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(web)
            .addFilters(new io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter(), security).build();
    }

    private String bearer(UUID author) throws Exception {
        var jwt = new com.nimbusds.jwt.SignedJWT(new com.nimbusds.jose.JWSHeader(com.nimbusds.jose.JWSAlgorithm.HS256),
            new com.nimbusds.jwt.JWTClaimsSet.Builder().subject(author.toString()).build());
        jwt.sign(new com.nimbusds.jose.crypto.MACSigner(new byte[32]));
        return "Bearer " + jwt.serialize();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void publicationPostReturnsCommittedOrPending(boolean available) throws Exception {
        var variation = new ExerciseCatalogResponse.Variation((short) 7, "V", "Variant", "Description", "Instructions", 1, 20, 1);
        var exercise = new ExerciseCatalogResponse.Exercise((short) 3, "E", "Exercise", "Base", "REPETITIONS", (short) 7, List.of(variation));
        when(catalog.getCatalog(anyString())).thenReturn(new ExerciseCatalogResponse(List.of(
            new ExerciseCatalogResponse.Category((short) 1, "C", "Category", List.of(exercise)))));
        var author = UUID.randomUUID();
        when(coinReservationClient.reserve(any(), eq(author), any(), eq(10L))).thenAnswer(call -> {
            if (!available) {
                throw io.grpc.Status.UNAVAILABLE.asRuntimeException();
            }
            return io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(call.getArgument(0).toString()).setHoldId(UUID.randomUUID().toString())
                .setOutcome(io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome.RESERVED).build();
        });
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/challenges")
            .header("Authorization", bearer(author)).header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType("application/json");
        var program = mapper.writeValueAsString(samplePayload(Instant.now().plusSeconds(120)).program());
        var mvc = mvc();
        int expected = available ? 201 : 202;
        var first = mvc.perform(request.content(program)).andReturn().getResponse();
        assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(expected);
        var replay = mvc.perform(request.content(program)).andReturn().getResponse();
        assertThat(replay.getContentAsString()).isEqualTo(first.getContentAsString());
        assertThat(mvc.perform(request.content(program.replace("Group", "Changed"))).andReturn().getResponse().getStatus()).isEqualTo(409);
        verify(catalog).getCatalog(anyString());
        verify(coinReservationClient).reserve(any(), eq(author), any(), eq(10L));
    }

    @Test
    void servesOwnerStatusAndHidesOtherOperations() throws Exception {
        var op = prepare(Instant.now().plusSeconds(120));
        var path = "/api/v1/challenge-operations/";
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path + op.getId())
            .header("Authorization", bearer(op.getCreatorUserId()));
        var mvc = mvc();
        mvc.perform(request).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("PENDING"));
        transactions.recordReserve(op.getId(), UUID.randomUUID(), false);
        transactions.finalizeReserved(op.getId());
        mvc.perform(request).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.result.challengeId").value(op.getChallengeId().toString()));
        var failed = prepare(Instant.now().plusSeconds(120));
        transactions.recordReserve(failed.getId(), null, true);
        var failure = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path + failed.getId())
            .header("Authorization", bearer(failed.getCreatorUserId()));
        mvc.perform(failure).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.error.code").value("insufficient_coins"));
        String previous = null;
        UUID requestId = UUID.randomUUID();
        for (UUID id : List.of(op.getId(), UUID.randomUUID())) {
            var foreign = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path + id)
                .header("Authorization", bearer(UUID.randomUUID())).header("X-Request-Id", requestId.toString());
            var result = mvc.perform(foreign).andReturn().getResponse();
            assertThat(result.getStatus()).isEqualTo(404);
            if (previous != null) assertThat(result.getContentAsString()).isEqualTo(previous);
            previous = result.getContentAsString();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"AFTER_COMMIT,false", "BEFORE_COMMIT,false", "BEFORE_COMMIT,true"})
    void recoversUnknownCommit(CommitFaultDriver.Fault failure, boolean expire,
                               @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc) {
        var op = prepare(Instant.now().plusSeconds(expire ? 4 : 120));
        var hold = UUID.randomUUID();
        transactions.recordReserve(op.getId(), hold, false);
        try {
            CommitFaultDriver.fault.set(failure);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> transactions.finalizeReserved(op.getId()))
                .isInstanceOf(RuntimeException.class);
            assertThat(CommitFaultDriver.fault.get()).isEqualTo(CommitFaultDriver.Fault.OFFLINE);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> processor.advance(op.getId()))
                .isInstanceOf(RuntimeException.class);
            verifyNoInteractions(coinReservationClient);
        } finally {
            CommitFaultDriver.fault.remove();
        }
        var state = operations.findById(op.getId()).orElseThrow().getState();
        assertThat(state).isEqualTo(failure == CommitFaultDriver.Fault.AFTER_COMMIT
            ? ChallengeCreationOperationState.SUCCEEDED : ChallengeCreationOperationState.RESERVED);
        String query = "SELECT count(*) FROM challenges WHERE id=?";
        assertThat(jdbc.sql(query).param(op.getChallengeId()).query(Long.class).single())
            .isEqualTo(state == ChallengeCreationOperationState.SUCCEEDED ? 1L : 0L);
        if (expire) {
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(8))
                .until(() -> Instant.now().isAfter(mapper.readValue(op.getPublicationPayload(), PublicationPayload.class).program().start().scheduledAt()));
        }
        processor.advance(op.getId());
        var recovered = operations.findById(op.getId()).orElseThrow();
        if (expire) {
            assertThat(recovered.getState()).isEqualTo(ChallengeCreationOperationState.RELEASING);
            when(coinReservationClient.release(eq(recovered.getReleaseOperationId()), eq(hold), eq(op.getChallengeId()), any()))
                .thenReturn(io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse.newBuilder()
                    .setReleaseOperationId(recovered.getReleaseOperationId().toString()).setHoldId(hold.toString())
                    .setOutcome(io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome.RELEASED).build());
            processor.advance(op.getId());
            assertThat(operations.findById(op.getId()).orElseThrow().getFailureCode()).isEqualTo("scheduled_start_passed");
        } else {
            assertThat(recovered.getState()).isEqualTo(ChallengeCreationOperationState.SUCCEEDED);
            verifyNoInteractions(coinReservationClient);
        }
        assertThat(jdbc.sql(query).param(op.getChallengeId()).query(Long.class).single()).isEqualTo(expire ? 0L : 1L);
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
        var stored = operations.findByCreatorAndKey(author, key).orElseThrow();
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
        var result  = POSTGRES.execInContainer(
            "psql", "-U", POSTGRES.getUsername(), "-d", POSTGRES.getDatabaseName(),
            "-Atc", "SELECT EXISTS (SELECT FROM pg_tables WHERE schemaname = 'public' AND tablename = 'challenges')"
        );

        assertEquals(0, result.getExitCode(), result.getStderr());
        assertEquals("t", result.getStdout().trim());
    }


}
