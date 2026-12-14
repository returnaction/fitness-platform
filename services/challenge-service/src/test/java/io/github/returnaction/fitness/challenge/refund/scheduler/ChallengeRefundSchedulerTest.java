package io.github.returnaction.fitness.challenge.refund.scheduler;

import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import io.github.returnaction.fitness.challenge.join.service.JoinResult;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import io.github.returnaction.fitness.challenge.publication.service.PublicationRequestFingerprint;
import io.github.returnaction.fitness.challenge.shared.grpc.SecureGrpcServer;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.grpc.Status;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason.CHALLENGE_CANCELLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
class ChallengeRefundSchedulerTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired ChallengeRefundScheduler scheduler;
    @Autowired ChallengeStartService start;
    @Autowired ChallengePublicationService publication;
    @Autowired PublicationRequestFingerprint fingerprint;
    @Autowired ChallengeJoinService joins;
    @Autowired JdbcClient jdbc;
    @MockitoBean SecureGrpcServer secureGrpcServer;
    @MockitoBean Clock clock;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean AccountsProfileClient accounts;
    @MockitoBean ExerciseCatalogClient catalog;

    private static final Instant NOW = Instant.parse("2030-01-15T12:00:00Z");
    private final UUID challenge = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();
    private final UUID authorKey = UUID.randomUUID();
    private final UUID playerKey = UUID.randomUUID();
    private final UUID authorHold = UUID.randomUUID();
    private final UUID playerHold = UUID.randomUUID();
    private UUID authorRefund;
    private UUID playerRefund;
    private final CreateChallengeRequest request = new CreateChallengeRequest("Group", null, ChallengeMode.GROUP,
        ChallengeVisibility.PUBLIC, 100L, new CreateChallengeRequest.Participants(3, null),
        new CreateChallengeRequest.Start(ChallengeStartMode.AT_SCHEDULE, NOW, new CreateChallengeRequest.Extension(0, null)),
        List.of(new CreateChallengeRequest.Day(1, List.of(new CreateChallengeRequest.Task(
            1, (short) 1, (short) 1, "REPETITIONS", 10L)))));

    @BeforeEach
    void cancelGroupWithTwoConfirmedStakes() {
        when(clock.instant()).thenReturn(NOW);
        jdbc.sql("""
            insert into challenges (id, creator_user_id, title, mode, stake_amount, min_participants, duration_days,
                start_mode, scheduled_start_at, extension_max_count, next_join_sequence)
            values (?, ?, 'Group', 'GROUP', 100, 3, 1, 'AT_SCHEDULE', ?, 0, 3)
            """).param(challenge).param(author).param(Timestamp.from(NOW)).update();
        jdbc.sql("""
            insert into challenge_participants (id, challenge_id, user_id, joined_at, join_sequence)
            values (gen_random_uuid(), ?, ?, now(), 1), (gen_random_uuid(), ?, ?, now(), 2)
            """).param(challenge).param(author).param(challenge).param(player).update();
        jdbc.sql("""
            insert into challenge_creation_operations (id, challenge_id, creator_user_id, idempotency_key,
                request_fingerprint, publication_payload, state, hold_id)
            values (gen_random_uuid(), ?, ?, ?, ?, '{}'::jsonb, 'SUCCEEDED', ?)
            """).param(challenge).param(author).param(authorKey).param(fingerprint.calculate(request)).param(authorHold).update();
        addConfirmedJoin(player, playerKey, playerHold);
        start.startOrCancelChallenge(challenge);
        authorRefund = refundId(author);
        playerRefund = refundId(player);
        when(coins.release(authorRefund, authorHold, challenge, CHALLENGE_CANCELLED)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return released(authorRefund, authorHold);
        });
    }

    @Test
    void retriesLostReplyWithSameIdsAndPreservesOriginalPublicationAndJoinResults() {
        when(coins.release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED))
            .thenThrow(Status.DEADLINE_EXCEEDED.asRuntimeException()).thenReturn(released(playerRefund, playerHold));
        scheduler.processRefunds();
        assertState(author, "REFUNDED");
        assertState(player, "PENDING");
        scheduler.processRefunds();
        verify(coins).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        scheduler.processRefunds();
        assertState(player, "REFUNDED");
        assertThat(publication.publish(author, authorKey, request, "test")).isEqualTo(new CreateChallengeResponse(challenge));
        assertThat(joins.join(player, challenge, playerKey)).isEqualTo(new JoinResult.Joined(challenge));
        verify(coins).release(authorRefund, authorHold, challenge, CHALLENGE_CANCELLED);
        verify(coins, times(2)).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);
        verifyNoMoreInteractions(coins);
    }

    @ParameterizedTest
    @EnumSource(value = Status.Code.class, names = {"PERMISSION_DENIED", "UNAUTHENTICATED"})
    void retriesPendingRefundsWhenAccessToCoinsIsRestored(Status.Code code) {
        doThrow(code.toStatus().asRuntimeException()).doReturn(released(authorRefund, authorHold))
            .when(coins).release(authorRefund, authorHold, challenge, CHALLENGE_CANCELLED);
        when(coins.release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED))
            .thenThrow(code.toStatus().asRuntimeException()).thenReturn(released(playerRefund, playerHold));

        scheduler.processRefunds();
        assertState(author, "PENDING");
        assertState(player, "PENDING");
        scheduler.processRefunds();
        verify(coins).release(authorRefund, authorHold, challenge, CHALLENGE_CANCELLED);
        verify(coins).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);

        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        scheduler.processRefunds();
        assertState(author, "REFUNDED");
        assertState(player, "REFUNDED");
        verify(coins, times(2)).release(authorRefund, authorHold, challenge, CHALLENGE_CANCELLED);
        verify(coins, times(2)).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"hold_not_found", "operation_id_conflict", "hold_not_releasable",
        "hold_challenge_mismatch", "invalid_coins_response"})
    void retriesSameRefundUntilCoinsConfirmsIt(String reason) {
        RuntimeException failure = switch (reason) {
            case "hold_not_found" -> Status.NOT_FOUND.withDescription(reason).asRuntimeException();
            case "operation_id_conflict" -> Status.ALREADY_EXISTS.withDescription(reason).asRuntimeException();
            case "invalid_coins_response" -> new InvalidCoinsResponseException();
            default -> Status.FAILED_PRECONDITION.withDescription(reason).asRuntimeException();
        };
        when(coins.release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED))
            .thenThrow(failure).thenThrow(failure).thenReturn(released(playerRefund, playerHold));
        scheduler.processRefunds();
        assertState(author, "REFUNDED");
        assertState(player, "PENDING");
        scheduler.processRefunds();
        verify(coins).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        scheduler.processRefunds();
        assertState(player, "PENDING");
        when(clock.instant()).thenReturn(NOW.plusSeconds(120));
        scheduler.processRefunds();
        assertState(player, "REFUNDED");
        verify(coins, times(3)).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);
        verify(coins).release(authorRefund, authorHold, challenge, CHALLENGE_CANCELLED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateReplyCannotFinishRefundAfterAnotherWorkerTakesIt(boolean oldReplyIsSuccess) {
        // Пока первая пода ждёт Coins, вторая забирает ту же ставку и теряет ответ.
        when(coins.release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED)).thenAnswer(call -> {
            when(clock.instant()).thenReturn(NOW.plusSeconds(60));
            scheduler.processRefunds();
            if (!oldReplyIsSuccess) {
                throw new InvalidCoinsResponseException();
            }
            return released(playerRefund, playerHold);
        }).thenThrow(Status.UNAVAILABLE.asRuntimeException()).thenReturn(released(playerRefund, playerHold));
        scheduler.processRefunds();
        assertState(player, "PENDING");
        when(clock.instant()).thenReturn(NOW.plusSeconds(120));
        scheduler.processRefunds();
        assertState(player, "REFUNDED");
        verify(coins, times(3)).release(playerRefund, playerHold, challenge, CHALLENGE_CANCELLED);
    }

    private void addConfirmedJoin(UUID user, UUID key, UUID hold) {
        jdbc.sql("""
            insert into challenge_join_operations (user_id, challenge_id, idempotency_key, amount, status, hold_id)
            values (?, ?, ?, 100, 'CONFIRMED', ?)
            """).param(user).param(challenge).param(key).param(hold).update();
    }

    private UUID refundId(UUID user) {
        return jdbc.sql("select refund_operation_id from challenge_participants where challenge_id=? and user_id=?")
            .param(challenge).param(user).query(UUID.class).single();
    }

    private void assertState(UUID user, String status) {
        assertThat(jdbc.sql("""
            select count(*) from challenge_participants where challenge_id=? and user_id=? and refund_status=?
                and status='JOINED' and (refund_next_attempt_at is not null) = (refund_status = 'PENDING')
            """).param(challenge).param(user).param(status).query(Long.class).single()).isOne();
    }

    private static ReleaseReservedCoinsResponse released(UUID operation, UUID hold) {
        return ReleaseReservedCoinsResponse.newBuilder().setOutcome(ReleaseOutcome.RELEASED)
            .setReleaseOperationId(operation.toString()).setHoldId(hold.toString()).build();
    }
}
