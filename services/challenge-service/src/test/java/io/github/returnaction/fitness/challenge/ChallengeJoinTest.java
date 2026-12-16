package io.github.returnaction.fitness.challenge;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.challenge.join.scheduler.ChallengeJoinRecoveryScheduler;
import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.discovery.dto.ParticipantProfile;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.join.service.JoinTransactions;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.shared.grpc.SecureGrpcServer;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.*;
import io.grpc.Status;
import jakarta.servlet.Filter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class ChallengeJoinTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> CommitFaultDriver.PREFIX + postgres.getJdbcUrl());
        registry.add("spring.datasource.driver-class-name", () -> CommitFaultDriver.class.getName());
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired JdbcClient jdbc;
    @Autowired Clock clock;
    @Autowired ChallengeJoinRecoveryScheduler recoveryScheduler;
    @Autowired JoinTransactions transactions;
    @Autowired ChallengeStartService startService;
    @Autowired ObjectMapper mapper;
    @MockitoBean SecureGrpcServer secureGrpcServer;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean AccountsProfileClient profiles;
    @MockitoBean ExerciseCatalogClient catalog;
    MockMvc mvc;
    final UUID group = UUID.randomUUID();
    final UUID author = UUID.randomUUID();
    final UUID player = UUID.randomUUID();
    final UUID key = UUID.randomUUID();
    final UUID hold = UUID.randomUUID();

    @BeforeEach
    void openLastSeat(@Autowired WebApplicationContext web,
                      @Autowired @Qualifier("springSecurityFilterChain") Filter security) {
        mvc = MockMvcBuilders.webAppContextSetup(web).addFilters(new RequestIdFilter(), security).build();
        jdbc.sql("""
            insert into challenges (id, creator_user_id, title, mode, stake_amount, min_participants,
                max_participants, duration_days, start_mode, extension_max_count, next_join_sequence)
            values (?, ?, 'Join test', 'GROUP', 10, 2, 2, 3, 'WHEN_FULL', 0, 2)
            """).param(group).param(author).update();
        jdbc.sql("""
            insert into challenge_days (id, challenge_id, day_number)
            select gen_random_uuid(), ?, n from generate_series(1,3) as n
            """).param(group).update();
        jdbc.sql("""
            insert into challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
            values (gen_random_uuid(), ?, ?, now(), 1)
            """).param(group).param(author).update();
    }

    private String bearer(UUID owner) throws Exception {
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
            new JWTClaimsSet.Builder().subject(owner.toString()).build());
        token.sign(new MACSigner(new byte[32]));
        return "Bearer " + token.serialize();
    }

    private ResultActions join(UUID owner, UUID target, UUID command) throws Exception {
        return mvc.perform(post("/api/v1/challenges/{id}/joins", target)
            .header("Authorization", bearer(owner)).header("Idempotency-Key", command));
    }

    private ResultActions read(UUID owner, UUID id, UUID requestId) throws Exception {
        return mvc.perform(get("/api/v1/challenge-operations/{id}", id)
            .header("Authorization", bearer(owner)).header("X-Request-Id", requestId));
    }

    private int participants() {
        return jdbc.sql("select count(*) from challenge_participants where challenge_id=?")
            .param(group).query(Integer.class).single();
    }

    @Test
    void detailKeepsCommittedRosterWhileAnotherPlayerJoinsDuringProfileLookup() throws Exception {
        UUID viewer = UUID.randomUUID();
        UUID authorProfile = UUID.randomUUID();
        UUID playerProfile = UUID.randomUUID();
        ParticipantProfile organizer = new ParticipantProfile(author, authorProfile, "Organizer");
        ParticipantProfile newcomer = new ParticipantProfile(player, playerProfile, "Newcomer");
        when(coins.reserve(any(), eq(player), eq(group), eq(10L)))
            .thenAnswer(call -> reserved(call.getArgument(0), hold));
        var lookupStarted = new CountDownLatch(1);
        var joined = new CountDownLatch(1);
        when(profiles.fetchParticipantProfiles(eq(List.of(author)), anyString(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            lookupStarted.countDown();
            assertThat(joined.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of(organizer);
        });
        when(profiles.fetchParticipantProfiles(eq(List.of(author, player)), anyString(), any()))
            .thenReturn(List.of(organizer, newcomer));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> mvc.perform(get("/api/v1/challenges/{id}", group)
                .header("Authorization", bearer(viewer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.joined").value(1))
                .andExpect(jsonPath("$.participants.length()").value(1))
                .andExpect(jsonPath("$.participants[0].publicProfileId").value(authorProfile.toString())));
            try {
                assertThat(lookupStarted.await(10, TimeUnit.SECONDS)).isTrue();
                join(player, group, key).andExpect(status().isOk());
            } finally {
                joined.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
        }
        for (String body : List.of("", "{invalid json")) {
            mvc.perform(get("/api/v1/challenges/{id}", group).contentType("application/json").content(body)
                    .header("Authorization", bearer(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.joined").value(2))
                .andExpect(jsonPath("$.participants.length()").value(2))
                .andExpect(jsonPath("$.participants[1].publicProfileId").value(playerProfile.toString()));
        }
        verify(profiles).fetchParticipantProfiles(eq(List.of(author)), anyString(), any());
        verify(profiles, times(2)).fetchParticipantProfiles(eq(List.of(author, player)), anyString(), any());
        verify(coins).reserve(any(), eq(player), eq(group), eq(10L));
        verifyNoMoreInteractions(coins, profiles);
        verifyNoInteractions(catalog);
        assertThat(participants()).isEqualTo(2);
        assertThat(jdbc.sql("select count(*) from challenge_join_operations where challenge_id=?")
            .param(group).query(Integer.class).single()).isOne();
    }

    @Test
    void inaccessibleDetailsAreRejectedBeforeProfileLookup() throws Exception {
        assertThatThrownBy(() -> jdbc.sql("update challenges set visibility='PRIVATE' where id=?")
            .param(group).update()).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.sql("update challenges set status='CANCELLED' where id=?").param(group).update();
        mvc.perform(get("/api/v1/challenges/{id}", group).header("Authorization", bearer(author)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("recruitment_closed"));
        jdbc.sql("update challenges set status='FINISHED' where id=?").param(group).update();
        mvc.perform(get("/api/v1/challenges/{id}", group).header("Authorization", bearer(player)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("recruitment_closed"));
        mvc.perform(get("/api/v1/challenges/{id}", UUID.randomUUID()).header("Authorization", bearer(player)))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("challenge_not_found"));
        mvc.perform(get("/api/v1/challenges/not-a-uuid").header("Authorization", bearer(player)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"));
        verifyNoInteractions(profiles, coins, catalog);
    }

    private UUID operation(UUID owner) {
        return jdbc.sql("select id from challenge_join_operations where user_id=? and challenge_id=?")
            .param(owner).param(group).query(UUID.class).single();
    }

    private ReserveCoinsForParticipationResponse reserved(UUID id, UUID holdId) {
        return ReserveCoinsForParticipationResponse.newBuilder().setJoinOperationId(id.toString())
            .setHoldId(holdId.toString()).setOutcome(ReserveOutcome.RESERVED).build();
    }

    private void retry(UUID id) {
        jdbc.sql("update challenge_join_operations set next_attempt_at=clock_timestamp() where id=?")
            .param(id).update();
        recoveryScheduler.recover();
    }

    @Test
    void lostReserveReplyReusesDurableCommandAndExposesOnlyOwnerStatus() throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L))).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(operation(player)).isEqualTo(call.<UUID>getArgument(0));
            throw Status.DEADLINE_EXCEEDED.asRuntimeException();
        }).thenAnswer(call -> reserved(call.getArgument(0), hold));

        var pending = join(player, group, key).andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("PENDING")).andReturn().getResponse();
        UUID id = operation(player);
        assertThat(mapper.readTree(pending.getContentAsString()).get("statusUrl").asString())
            .isEqualTo("/api/v1/challenge-operations/" + id);
        join(player, group, key).andExpect(status().isAccepted())
            .andExpect(jsonPath("$.operationId").value(id.toString()));
        join(player, group, UUID.randomUUID()).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("join_in_progress"));
        join(player, UUID.randomUUID(), key).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("idempotency_key_conflict"));
        UUID requestId = UUID.randomUUID();
        read(player, id, requestId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        String foreign = read(author, id, requestId).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value("operation_not_found")).andReturn().getResponse().getContentAsString();
        assertThat(read(author, UUID.randomUUID(), requestId).andExpect(status().isNotFound())
            .andReturn().getResponse().getContentAsString()).isEqualTo(foreign);

        retry(id);
        read(player, id, requestId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
            .andExpect(jsonPath("$.result.participationStatus").value("JOINED"));
        join(player, group, key).andExpect(status().isOk()).andExpect(jsonPath("$.challengeId").value(group.toString()));
        join(player, group, UUID.randomUUID()).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("already_joined"));
        assertThat(participants()).isEqualTo(2);
        verify(coins, times(2)).reserve(id, player, group, 10);
        verifyNoMoreInteractions(coins);
    }

    @Test
    void insufficientFundsOnlyLocksAttemptForReservationAndItsResult() throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L))).thenAnswer(call ->
            ReserveCoinsForParticipationResponse.newBuilder().setJoinOperationId(call.getArgument(0).toString())
                .setOutcome(ReserveOutcome.INSUFFICIENT_FUNDS).build());
        List<String> sql = new ArrayList<>();
        CommitFaultDriver.preparedStatements.set(sql);
        try {
            join(player, group, key).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("insufficient_coins"));
        } finally {
            CommitFaultDriver.preparedStatements.remove();
        }
        assertThat(sql.stream().map(statement -> statement.toLowerCase(Locale.ROOT))
            .filter(statement -> statement.contains("from challenge_join_operations") && statement.contains(" for ")))
            .hasSize(2);
        verify(coins).reserve(any(), eq(player), eq(group), eq(10L));
        verifyNoMoreInteractions(coins);
    }

    @Test
    void insufficientFundsReplaysAfterTopUpAndNewKeyCanJoin() throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L))).thenAnswer(call ->
            ReserveCoinsForParticipationResponse.newBuilder().setJoinOperationId(call.getArgument(0).toString())
                .setOutcome(ReserveOutcome.INSUFFICIENT_FUNDS).build()).thenAnswer(call -> reserved(call.getArgument(0), hold));
        for (int attempt = 0; attempt < 2; attempt++) {
            UUID postRequestId = UUID.randomUUID();
            mvc.perform(post("/api/v1/challenges/{id}/joins", group)
                    .header("Authorization", bearer(player)).header("Idempotency-Key", key)
                    .header("X-Request-Id", postRequestId))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("insufficient_coins"))
                .andExpect(jsonPath("$.error.requestId").value(postRequestId.toString()));
        }
        UUID operationId = operation(player);
        UUID readRequestId = UUID.randomUUID();
        read(player, operationId, readRequestId).andExpect(status().isOk())
            .andExpect(jsonPath("$.operationId").value(operationId.toString()))
            .andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.result").doesNotExist())
            .andExpect(jsonPath("$.error.code").value("insufficient_coins"))
            .andExpect(jsonPath("$.error.requestId").value(readRequestId.toString()));
        assertThat(participants()).isOne();
        join(player, group, UUID.randomUUID()).andExpect(status().isOk());
        verify(coins, times(2)).reserve(any(), eq(player), eq(group), eq(10L));
        assertThat(participants()).isEqualTo(2);
    }

    @Test
    void twoReservedPlayersRaceForLastSeatAndLoserRecoversLostReleaseReply() throws Exception {
        jdbc.sql("update challenges set mode='HEAD_TO_HEAD', stake_amount=100 where id=?").param(group).update();
        jdbc.sql("""
            insert into challenge_tasks (id, challenge_day_id, position, exercise_id, variation_id, target_value,
                                         target_snapshot, exercise_snapshot)
            select gen_random_uuid(), id, 1, 1, 1, 10, '{"metric":"REPETITIONS","value":10,"unit":"REP"}',
                   '{"schemaVersion":1,"exerciseId":1,"variationId":1,"exerciseName":"Squat","variationName":"Classic"}'
            from challenge_days where challenge_id=?
            """).param(group).update();
        var program = taskDays();
        UUID other = UUID.randomUUID();
        UUID otherKey = UUID.randomUUID();
        var bothReserved = new CyclicBarrier(2);
        var holds = Map.of(player, hold, other, UUID.randomUUID());
        when(coins.reserve(any(), any(), eq(group), eq(100L))).thenAnswer(call -> {
            bothReserved.await(15, TimeUnit.SECONDS);
            return reserved(call.getArgument(0), holds.get(call.<UUID>getArgument(1)));
        });
        when(coins.release(any(), any(), eq(group), eq(ReleaseReason.JOIN_NOT_CONFIRMED)))
            .thenThrow(Status.UNAVAILABLE.asRuntimeException()).thenAnswer(call ->
                ReleaseReservedCoinsResponse.newBuilder().setHoldId(call.getArgument(1).toString())
                    .setReleaseOperationId(call.getArgument(0).toString()).setOutcome(ReleaseOutcome.RELEASED).build());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> join(player, group, key).andReturn().getResponse().getStatus());
            var second = pool.submit(() -> join(other, group, otherKey).andReturn().getResponse().getStatus());
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 202);
            UUID loser = first.get() == 202 ? player : other;
            UUID winner = loser.equals(player) ? other : player;
            Instant start = assertStarted(2);
            assertThat(taskDays()).hasSize(3).isEqualTo(program);
            assertThat(jdbc.sql("""
                select s.status from participant_task_states s
                join challenge_participants p on p.id=s.participant_id
                join challenge_tasks t on t.id=s.task_id
                join challenge_days d on d.id=t.challenge_day_id
                where p.challenge_id=? and d.challenge_id=p.challenge_id
                """).param(group).query(String.class).list()).hasSize(6).containsOnly("NOT_STARTED");
            assertThat(jdbc.sql("""
                select sum(c.stake_amount) from challenge_participants p join challenges c on c.id=p.challenge_id
                where c.id=? and p.status='ACTIVE'
                """).param(group).query(Long.class).single()).isEqualTo(200);
            assertThat(jdbc.sql("select status from challenge_join_operations where id=?")
                .param(operation(winner)).query(String.class).single()).isEqualTo("CONFIRMED");
            for (UUID member : List.of(author, winner)) {
                mvc.perform(get("/api/v1/challenges/me").header("Authorization", bearer(member)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].status").value("ACTIVE"))
                    .andExpect(jsonPath("$.items[0].participationStatus").value("ACTIVE"));
            }
            join(UUID.randomUUID(), group, UUID.randomUUID()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("recruitment_closed"));
            assertThat(jdbc.sql("select user_id from challenge_participants where challenge_id=?")
                .param(group).query(UUID.class).list()).containsExactlyInAnyOrder(author, winner);
            UUID id = operation(loser);
            UUID release = jdbc.sql("select release_operation_id from challenge_join_operations where id=?")
                .param(id).query(UUID.class).single();
            read(loser, id, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.error").doesNotExist());
            join(loser, group, loser.equals(player) ? key : otherKey).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.operationId").value(id.toString()));
            retry(id);
            read(loser, id, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.error.code").value("challenge_full"));
            join(loser, group, loser.equals(player) ? key : otherKey).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("challenge_full"));
            join(winner, group, winner.equals(player) ? key : otherKey).andExpect(status().isOk())
                .andExpect(jsonPath("$.challengeId").value(group.toString()))
                .andExpect(jsonPath("$.participationStatus").value("JOINED"));
            assertThat(participants()).isEqualTo(2);
            verify(coins, times(2)).release(release, holds.get(loser), group, ReleaseReason.JOIN_NOT_CONFIRMED);
            assertThat(assertStarted(2)).isEqualTo(start);
            verify(coins).reserve(operation(winner), winner, group, 100);
            verify(coins).reserve(id, loser, group, 100);
            verifyNoMoreInteractions(coins);
        }
    }

    private List<Map<String, Object>> taskDays() {
        return jdbc.sql("""
            select t.id, t.challenge_day_id from challenge_tasks t join challenge_days d on d.id=t.challenge_day_id
            where d.challenge_id=? order by d.day_number, t.position
            """).param(group).query().listOfRows();
    }

    private Instant assertStarted(int size) {
        Instant start = jdbc.sql("select started_at from challenges where id=? and status='ACTIVE'")
            .param(group).query(java.sql.Timestamp.class).single().toInstant();
        assertThat(jdbc.sql("select status from challenge_participants where challenge_id=?")
            .param(group).query(String.class).list()).hasSize(size).containsOnly("ACTIVE");
        assertThat(jdbc.sql("""
            select d.day_number from challenge_days d join challenges c on c.id=d.challenge_id
            where c.id=? and d.opens_at=c.started_at + (d.day_number-1) * interval '24 hours'
              and d.deadline_at=d.opens_at + interval '24 hours' order by d.day_number
            """).param(group).query(Integer.class).list()).containsExactly(1, 2, 3);
        return start;
    }

    private void assertWaiting(int size) {
        assertThat(jdbc.sql("select status='OPEN' and started_at is null from challenges where id=?")
            .param(group).query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("select status from challenge_participants where challenge_id=?")
            .param(group).query(String.class).list()).hasSize(size).containsOnly("JOINED");
        assertThat(jdbc.sql("select count(*) from challenge_days where challenge_id=? and opens_at is null and deadline_at is null")
            .param(group).query(Integer.class).single()).isEqualTo(3);
    }

    @Test
    void startRequiresCallerTransaction(@Autowired ChallengeRepository challenges) {
        var challenge = challenges.findById(group).orElseThrow();
        assertThatThrownBy(() -> startService.startWhenFull(challenge, Instant.now()))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertWaiting(1);
    }

    @Test
    void groupWaitsPastMinimumAndStartsWithSixthConfirmedMember() throws Exception {
        jdbc.sql("update challenges set min_participants=3, max_participants=6 where id=?").param(group).update();
        when(coins.reserve(any(), any(), eq(group), eq(10L)))
            .thenAnswer(call -> reserved(call.getArgument(0), UUID.randomUUID()));
        for (int size = 2; size <= 6; size++) {
            UUID member = UUID.randomUUID();
            join(member, group, UUID.randomUUID()).andExpect(status().isOk())
                .andExpect(jsonPath("$.participationStatus").value("JOINED"));
            verify(coins).reserve(operation(member), member, group, 10);
            if (size < 6) {
                assertWaiting(size);
            }
        }
        assertStarted(6);
        verifyNoMoreInteractions(coins);
    }

    @Test
    void parallelReplayWhileReserveIsInFlightUsesOriginalOperation() throws Exception {
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        when(coins.reserve(any(), eq(player), eq(group), eq(10L))).thenAnswer(call -> {
            entered.countDown();
            assertThat(proceed.await(15, TimeUnit.SECONDS)).isTrue();
            return reserved(call.getArgument(0), hold);
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var original = pool.submit(() -> join(player, group, key).andReturn().getResponse());
            try {
                assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();
                join(player, group, key).andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.operationId").value(operation(player).toString()));
            } finally {
                proceed.countDown();
            }
            // Discard the first POST result, as a disconnected caller would.
            original.get(15, TimeUnit.SECONDS);
            join(player, group, key).andExpect(status().isOk())
                .andExpect(jsonPath("$.participationStatus").value("JOINED"));
            assertThat(participants()).isEqualTo(2);
            verify(coins).reserve(operation(player), player, group, 10);
            verifyNoMoreInteractions(coins);
        }
    }

    private Instant scheduleGroup() {
        Instant deadline = clock.instant().plusSeconds(3).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        jdbc.sql("""
            update challenges set start_mode='AT_SCHEDULE', scheduled_start_at=?
            where id=?
            """).param(java.sql.Timestamp.from(deadline)).param(group).update();
        return deadline;
    }

    private void awaitDeadline(Instant deadline) {
        Awaitility.await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> !clock.instant().isBefore(deadline));
    }

    @Test
    void reservationConfirmedAfterCancellationIsReleasedByJoin() throws Exception {
        Instant deadline = scheduleGroup();
        when(coins.reserve(any(), eq(player), eq(group), eq(10L))).thenAnswer(call -> {
            awaitDeadline(deadline);
            startService.startOrCancelChallenge(group);
            return reserved(call.getArgument(0), hold);
        });
        when(coins.release(any(), eq(hold), eq(group), eq(ReleaseReason.JOIN_NOT_CONFIRMED))).thenAnswer(call ->
            ReleaseReservedCoinsResponse.newBuilder().setOutcome(ReleaseOutcome.RELEASED)
                .setHoldId(hold.toString()).setReleaseOperationId(call.getArgument(0).toString()).build());
        join(player, group, key).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("recruitment_closed"));
        assertThat(jdbc.sql("select user_id from challenge_participants where challenge_id=?")
            .param(group).query(UUID.class).list()).containsExactly(author);
        assertThat(jdbc.sql("select refund_status from challenge_participants where challenge_id=?")
            .param(group).query(String.class).single()).isEqualTo("PENDING");
        mvc.perform(get("/api/v1/challenges/{id}", group).header("Authorization", bearer(player)))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("recruitment_closed"));
        verifyNoInteractions(profiles);
        verify(coins).release(any(), eq(hold), eq(group), eq(ReleaseReason.JOIN_NOT_CONFIRMED));
    }

    @Test
    void deadlinePassesWhileSeatDecisionWaitsForLock(@Autowired TransactionTemplate tx) throws Exception {
        UUID id = transactions.register(player, group, key).operation().getId();
        transactions.reserved(id, hold);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var decision = tx.execute(ignored -> {
                Instant deadline = scheduleGroup();
                Future<?> waiting = pool.submit(() -> transactions.confirmParticipationOrPrepareRelease(id));
                Awaitility.await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("""
                    select exists(select 1 from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid)))
                    """).query(Boolean.class).single());
                assertThat(clock.instant()).isBefore(deadline);
                awaitDeadline(deadline);
                return waiting;
            });
            decision.get(15, TimeUnit.SECONDS);
        }
        assertThat(participants()).isOne();
        read(player, id, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        startService.startOrCancelChallenge(group);
        assertThat(jdbc.sql("""
            select user_id from challenge_participants where challenge_id=? and refund_status='PENDING'
            """).param(group).query(UUID.class).list()).containsExactly(author);
        UUID release = jdbc.sql("select release_operation_id from challenge_join_operations where id=?")
            .param(id).query(UUID.class).single();
        when(coins.release(release, hold, group, ReleaseReason.JOIN_NOT_CONFIRMED)).thenReturn(
            ReleaseReservedCoinsResponse.newBuilder().setOutcome(ReleaseOutcome.RELEASED)
                .setHoldId(hold.toString()).setReleaseOperationId(release.toString()).build());
        recoveryScheduler.recover();
        join(player, group, key).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("scheduled_start_passed"));
        verify(coins).release(release, hold, group, ReleaseReason.JOIN_NOT_CONFIRMED);
        verifyNoMoreInteractions(coins);
    }

    @Test
    void timelySeatDecisionCommitsAfterDeadline(@Autowired TransactionTemplate tx) throws Exception {
        UUID id = transactions.register(player, group, key).operation().getId();
        transactions.reserved(id, hold);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> start = tx.execute(ignored -> {
                Instant deadline = scheduleGroup();
                transactions.confirmParticipationOrPrepareRelease(id);
                awaitDeadline(deadline);
                Future<?> waiting = pool.submit(() -> startService.startOrCancelChallenge(group));
                Awaitility.await().pollInSameThread().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("""
                    select exists(select 1 from pg_locks where not granted and pg_backend_pid() = any(pg_blocking_pids(pid)))
                    """).query(Boolean.class).single());
                return waiting;
            });
            start.get(15, TimeUnit.SECONDS);
        }
        assertStarted(2);
        join(player, group, key).andExpect(status().isOk());
        assertThat(jdbc.sql("""
            select p.joined_at < c.scheduled_start_at from challenge_participants p join challenges c on c.id=p.challenge_id
            where c.id=? and p.user_id=?
            """).param(group).param(player).query(Boolean.class).single()).isTrue();
        verifyNoInteractions(coins);
    }

    @Test
    void ineligibleRequestsDoNotStartAReservation() throws Exception {
        join(author, group, key).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("already_joined"));
        join(player, UUID.randomUUID(), key).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error.code").value("challenge_not_found"));
        jdbc.sql("update challenges set status='CANCELLED' where id=?").param(group).update();
        join(player, group, key).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("recruitment_closed"));
        jdbc.sql("""
            update challenges set status='OPEN', start_mode='AT_SCHEDULE', scheduled_start_at=clock_timestamp()
            where id=?
            """).param(group).update();
        join(player, group, key).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("scheduled_start_passed"));
        assertThat(jdbc.sql("select count(*) from challenge_join_operations where challenge_id=?")
            .param(group).query(Integer.class).single()).isZero();
        verifyNoInteractions(coins);
    }

    @ParameterizedTest
    @EnumSource(value = CommitFaultDriver.Fault.class, names = {"BEFORE_COMMIT", "AFTER_COMMIT"})
    void recoveryReadsAtomicSeatDecisionAfterLostCommit(CommitFaultDriver.Fault fault) throws Exception {
        UUID id = transactions.register(player, group, key).operation().getId();
        transactions.reserved(id, hold);
        try {
            CommitFaultDriver.fault.set(fault);
            assertThatThrownBy(() -> transactions.confirmParticipationOrPrepareRelease(id))
                .isInstanceOf(RuntimeException.class);
            assertThat(CommitFaultDriver.fault.get()).isEqualTo(CommitFaultDriver.Fault.OFFLINE);
        } finally {
            CommitFaultDriver.fault.remove();
        }
        boolean committed = fault == CommitFaultDriver.Fault.AFTER_COMMIT;
        Instant initialStart = null;
        if (committed) {
            initialStart = assertStarted(2);
        } else {
            assertWaiting(1);
            assertThat(jdbc.sql("select status from challenge_join_operations where id=?")
                .param(id).query(String.class).single()).isEqualTo("RESERVED");
        }
        read(player, id, key).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(committed ? "SUCCEEDED" : "PENDING"));
        recoveryScheduler.recover();
        join(player, group, key).andExpect(status().isOk()).andExpect(jsonPath("$.participationStatus").value("JOINED"));
        Instant recoveredStart = assertStarted(2);
        if (committed) {
            assertThat(recoveredStart).isEqualTo(initialStart);
        }
        verifyNoInteractions(coins);
    }

    @Test
    void rejectsMalformedChallengeIdBeforeReserving() throws Exception {
        mvc.perform(post("/api/v1/challenges/not-a-uuid/joins")
                .header("Authorization", bearer(player)).header("Idempotency-Key", key))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("invalid_request"))
            .andExpect(result -> assertThat(result.getResolvedException()).isInstanceOf(MethodArgumentTypeMismatchException.class));
        assertThat(jdbc.sql("select count(*) from challenge_join_operations where user_id=?")
            .param(player).query(Integer.class).single()).isZero();
        verifyNoInteractions(coins);
    }

    @Test
    void acceptsUppercasePathIdsAndReplaysShortKeyInFullForm() throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L)))
            .thenAnswer(call -> reserved(call.getArgument(0), hold));
        mvc.perform(post("/api/v1/challenges/{id}/joins", group.toString().toUpperCase(Locale.ROOT))
                .header("Authorization", bearer(player)).header("Idempotency-Key", "1-1-1-1-1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.challengeId").value(group.toString()));
        join(player, group, UUID.fromString("00000001-0001-0001-0001-000000000001"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.challengeId").value(group.toString()));

        UUID id = operation(player);
        mvc.perform(get("/api/v1/challenge-operations/{id}", id.toString().toUpperCase(Locale.ROOT))
                .header("Authorization", bearer(player)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.operationId").value(id.toString()))
            .andExpect(jsonPath("$.result.participationStatus").value("JOINED"));
        verify(coins).reserve(id, player, group, 10L);
    }

    @Test
    void rejectsMissingOrMalformedKeyBeforeReserving() throws Exception {
        var request = post("/api/v1/challenges/{id}/joins", group).header("Authorization", bearer(player))
            .contentType("application/json").content("{}");
        mvc.perform(request).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value("invalid_request"));
        mvc.perform(request.header("Idempotency-Key", "not-a-uuid")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value("invalid_request"));
        assertThat(jdbc.sql("select count(*) from challenge_join_operations where challenge_id=?")
            .param(group).query(Integer.class).single()).isZero();
        verifyNoInteractions(coins);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00000001-0001-0001-0001-000000000001", "ABCDEF01-ABCD-4000-8000-012345ABCDEF"})
    void acceptsFullUuidKeyAndReplaysItsCanonicalForm(String header) throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L)))
            .thenAnswer(call -> reserved(call.getArgument(0), hold));
        mvc.perform(post("/api/v1/challenges/{id}/joins", group).header("Authorization", bearer(player))
            .header("Idempotency-Key", header))
            .andExpect(status().isOk()).andExpect(jsonPath("$.participationStatus").value("JOINED"));

        join(player, group, UUID.fromString(header)).andExpect(status().isOk())
            .andExpect(jsonPath("$.participationStatus").value("JOINED"));
        verify(coins).reserve(operation(player), player, group, 10L);
        verifyNoMoreInteractions(coins);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void activeHoldForAnotherCommandIsNeverReleased(boolean joinedDuringReserve) throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L))).thenAnswer(call -> {
            if (joinedDuringReserve) {
                jdbc.sql("""
                    insert into challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
                    values (gen_random_uuid(), ?, ?, now(), 2)
                    """).param(group).param(player).update();
            }
            return ReserveCoinsForParticipationResponse.newBuilder().setJoinOperationId(call.getArgument(0).toString())
                .setOutcome(ReserveOutcome.ACTIVE_HOLD_EXISTS).build();
        }).thenAnswer(call -> reserved(call.getArgument(0), hold));
        String reason = joinedDuringReserve ? "already_joined" : "stake_already_reserved";
        join(player, group, key).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value(reason));
        UUID id = operation(player);
        assertThat(participants()).isEqualTo(joinedDuringReserve ? 2 : 1);
        recoveryScheduler.recover();
        if (!joinedDuringReserve) {
            UUID nextKey = UUID.randomUUID();
            join(player, group, nextKey).andExpect(status().isOk())
                .andExpect(jsonPath("$.participationStatus").value("JOINED"));
            UUID nextId = jdbc.sql("select id from challenge_join_operations where user_id=? and idempotency_key=?")
                .param(player).param(nextKey).query(UUID.class).single();
            assertThat(nextId).isNotEqualTo(id);
            verify(coins).reserve(nextId, player, group, 10);
        }
        join(player, group, key).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value(reason));
        read(player, id, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.error.code").value(reason));
        verify(coins).reserve(id, player, group, 10);
        verifyNoMoreInteractions(coins);
        assertThat(participants()).isEqualTo(2);
    }

    @Test
    void recoveryResolvesLostConflictingReservationReplyAfterDeadline() throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L)))
            .thenThrow(Status.DEADLINE_EXCEEDED.asRuntimeException())
            .thenAnswer(call -> ReserveCoinsForParticipationResponse.newBuilder()
                .setJoinOperationId(call.getArgument(0).toString()).setOutcome(ReserveOutcome.ACTIVE_HOLD_EXISTS).build());
        join(player, group, key).andExpect(status().isAccepted());
        UUID id = operation(player);
        jdbc.sql("""
            update challenges set start_mode='AT_SCHEDULE', scheduled_start_at=clock_timestamp() where id=?
            """).param(group).update();
        retry(id);
        read(player, id, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
            .andExpect(jsonPath("$.error.code").value("stake_already_reserved"));
        join(player, group, key).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error.code").value("stake_already_reserved"));
        verify(coins, times(2)).reserve(id, player, group, 10);
        verifyNoMoreInteractions(coins);
        assertThat(participants()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"userId\":\"other\"}", "{\"amount\":1}", "[]", "null", ""})
    void ignoresRequestBodyWhenJoining(String body) throws Exception {
        when(coins.reserve(any(), eq(player), eq(group), eq(10L)))
            .thenAnswer(call -> reserved(call.getArgument(0), hold));
        mvc.perform(post("/api/v1/challenges/{id}/joins", group).header("Authorization", bearer(player))
            .header("Idempotency-Key", key).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.participationStatus").value("JOINED"));
        verify(coins).reserve(operation(player), player, group, 10L);
    }
}
