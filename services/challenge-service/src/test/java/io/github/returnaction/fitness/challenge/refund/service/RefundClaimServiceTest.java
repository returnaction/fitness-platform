package io.github.returnaction.fitness.challenge.refund.service;

import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeParticipantEntity;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.refund.dto.RefundForProcessing;
import io.github.returnaction.fitness.challenge.shared.grpc.SecureGrpcServer;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Testcontainers
@SpringBootTest(properties = {"challenge.refunds.batch-size=2", "challenge.coins-grpc.deadline-seconds=1"})
@ActiveProfiles("test")
class RefundClaimServiceTest {
    private static final Instant NOW = Instant.parse("2030-01-15T12:00:00Z");
    private final Map<UUID, UUID> holdsByParticipant = new HashMap<>();
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired RefundClaimService claims;
    @Autowired ChallengeStartService start;
    @Autowired ChallengeParticipantRepository participants;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcClient jdbc;
    @MockitoBean SecureGrpcServer secureGrpcServer;
    @MockitoBean Clock clock;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean AccountsProfileClient profiles;
    @MockitoBean ExerciseCatalogClient catalog;

    @BeforeEach
    void setApplicationTime() {
        when(clock.instant()).thenReturn(NOW);
    }

    @AfterEach
    void clearRefunds() {
        verifyNoInteractions(coins, profiles, catalog);
        jdbc.sql("delete from challenge_join_operations").update();
        jdbc.sql("delete from challenge_creation_operations").update();
        jdbc.sql("delete from challenge_participants").update();
        jdbc.sql("delete from challenges").update();
    }

    @Test
    void committedClaimSurvivesCallerRollbackAndRetriesSameCommandAfterExpiry() {
        UUID author = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        UUID challenge = cancelGroup(author, player);
        List<RefundForProcessing> expected = List.of(nextClaim(author), nextClaim(player));
        Instant nextAttemptAt = NOW.plusSeconds(6);
        clearInvocations(clock);

        // Даже при остановке вызывающего до RPC захват уже зафиксирован своим коммитом.
        tx.executeWithoutResult(caller -> {
            assertThat(claims.takeRefundsForProcessing()).containsExactlyInAnyOrderElementsOf(expected);
            caller.setRollbackOnly();
        });
        verify(clock).instant();
        for (RefundForProcessing claim : expected) {
            ChallengeParticipantEntity row = participants.findById(claim.participantId()).orElseThrow();
            assertThat(row.getRefundStatus()).isEqualTo(RefundStatus.PENDING);
            assertThat(row.getVersion()).isEqualTo(claim.version());
            assertThat(row.getRefundOperationId()).isEqualTo(claim.refundOperationId());
            assertThat(row.getUpdatedAt()).isEqualTo(NOW);
            assertThat(row.getRefundNextAttemptAt()).isEqualTo(nextAttemptAt);
        }
        when(clock.instant()).thenReturn(nextAttemptAt.minusNanos(1000));
        assertThat(claims.takeRefundsForProcessing()).isEmpty();
        when(clock.instant()).thenReturn(nextAttemptAt);
        List<RefundForProcessing> retry = claims.takeRefundsForProcessing();
        for (RefundForProcessing original : expected) {
            assertThat(retry).contains(new RefundForProcessing(original.participantId(), challenge,
                original.refundOperationId(), original.holdId(), original.version() + 1));
        }
        assertThat(retry).hasSize(2);
    }

    @Test
    void anotherConnectionClaimsOtherRowsBeforeFirstClaimCommits() {
        UUID first = new UUID(0, 1);
        UUID second = new UUID(0, 2);
        cancelGroup(first, second);
        RefundForProcessing expectedFirst = nextClaim(first);
        RefundForProcessing expectedSecond = nextClaim(second);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            tx.executeWithoutResult(ignored -> {
                assertThat(participants.takeRefundsForProcessing(1, NOW, NOW.plusSeconds(60))).containsExactly(expectedFirst);
                List<RefundForProcessing> independent = CompletableFuture.supplyAsync(claims::takeRefundsForProcessing, pool)
                    .orTimeout(4, TimeUnit.SECONDS).join();
                assertThat(independent).containsExactly(expectedSecond);
            });
        }
        assertThat(claims.takeRefundsForProcessing()).isEmpty();
    }

    @Test
    void claimsOldestDuePendingRefundsUpToBatchSize() {
        UUID[] ids = new UUID[6];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = new UUID(0, i + 1);
        }
        cancelGroup(ids[0], ids[2], ids[3]);
        cancelGroup(ids[1], ids[4], ids[5]);
        jdbc.sql("""
            update challenge_participants set refund_next_attempt_at = case
                when id in (?,?) then timestamptz '2000-01-01'
                when id = ? then timestamptz '2000-01-02'
                else cast(? as timestamptz) end
            """).param(ids[1]).param(ids[2]).param(ids[0]).param(Timestamp.from(NOW.plusSeconds(3600))).update();
        jdbc.sql("""
            update challenge_participants set refund_status=null, refund_operation_id=null, refund_next_attempt_at=null
            where id=?
            """).param(ids[4]).update();
        jdbc.sql("""
            update challenge_participants set refund_status='REFUNDED', refund_next_attempt_at=null where id=?
            """).param(ids[5]).update();

        assertThat(claims.takeRefundsForProcessing()).extracting(RefundForProcessing::participantId)
            .containsExactlyInAnyOrder(ids[1], ids[2]);
        assertThat(claims.takeRefundsForProcessing()).extracting(RefundForProcessing::participantId).containsExactly(ids[0]);
        assertThat(claims.takeRefundsForProcessing()).isEmpty();
        for (int i = 3; i < ids.length; i++) {
            assertThat(participants.findById(ids[i]).orElseThrow().getVersion()).isEqualTo(1L);
        }
    }

    /** Отменяет реальную группу через T004, чтобы она назначила UUID автору и остальным игрокам. */
    private UUID cancelGroup(UUID... participantIds) {
        UUID challenge = UUID.randomUUID();
        UUID author = UUID.randomUUID();
        jdbc.sql("""
            insert into challenges (id, creator_user_id, title, mode, stake_amount, min_participants, duration_days,
                start_mode, scheduled_start_at, extension_max_count, next_join_sequence)
            values (?, ?, 'Test refund claim', 'GROUP', 100, ?, 1, 'AT_SCHEDULE', ?, 0, ?)
            """).param(challenge).param(author).param(participantIds.length + 1)
            .param(Timestamp.from(NOW.minusSeconds(60))).param(participantIds.length + 1).update();
        for (int i = 0; i < participantIds.length; i++) {
            UUID user = i == 0 ? author : UUID.randomUUID();
            UUID hold = UUID.randomUUID();
            holdsByParticipant.put(participantIds[i], hold);
            if (i == 0) {
                jdbc.sql("""
                    insert into challenge_creation_operations (id, creator_user_id, idempotency_key, request_fingerprint,
                        challenge_id, publication_payload, state, hold_id)
                    values (gen_random_uuid(), ?, gen_random_uuid(), 'test', ?, '{}', 'SUCCEEDED', ?)
                    """).param(user).param(challenge).param(hold).update();
            } else {
                jdbc.sql("""
                    insert into challenge_join_operations (user_id, challenge_id, idempotency_key, amount, status, hold_id)
                    values (?, ?, gen_random_uuid(), 100, 'CONFIRMED', ?)
                    """).param(user).param(challenge).param(hold).update();
            }
            jdbc.sql("""
                insert into challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
                values (?, ?, ?, ?, ?)
                """).param(participantIds[i]).param(challenge).param(user)
                .param(Timestamp.from(NOW.minusSeconds(120))).param(i + 1).update();
        }
        start.startOrCancelChallenge(challenge);
        return challenge;
    }

    private RefundForProcessing nextClaim(UUID id) {
        ChallengeParticipantEntity row = participants.findById(id).orElseThrow();
        return new RefundForProcessing(id, row.getChallenge().getId(), row.getRefundOperationId(),
            holdsByParticipant.get(id), row.getVersion() + 1);
    }
}
