package io.github.returnaction.fitness.coins.stake;

import static io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome.*;
import static org.assertj.core.api.Assertions.*;

import io.github.returnaction.fitness.coins.stake.exception.StakeOperationConflictException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldChallengeMismatchException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotFoundException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotReleasableException;
import io.github.returnaction.fitness.coins.stake.exception.StakeSetClosedException;
import io.github.returnaction.fitness.coins.stake.service.StakeReservationService;
import io.github.returnaction.fitness.coins.stake.service.StakeReleaseService;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.github.returnaction.fitness.coins.shared.grpc.SecureGrpcServer;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@ActiveProfiles("test")
@Testcontainers
class StakeReservationIntegrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @MockitoBean SecureGrpcServer grpcServer;
    @Autowired StakeReservationService service;
    @Autowired StakeReleaseService releaseService;
    @Autowired EntityManager db;
    @Autowired TransactionTemplate transactions;

    private final UUID user = UUID.randomUUID();
    private final UUID challenge = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();

    @Test
    void concurrentReserveRepeatsCreateOneHoldAndOneLedgerEntry() throws Exception {
        createWallet(30);
        var responses = runConcurrently(() -> service.reserve(operation, user, challenge, 10));

        assertThat(responses.get(0).getOutcome()).isEqualTo(RESERVED);
        assertThat(responses.get(1)).isEqualTo(responses.get(0));
        assertBalances(20, 10);
        assertThat(value("select count(*) from coin_holds where challenge_id=:id", challenge)).isEqualTo(1L);
        assertThat(value("select count(*) from coin_stake_operations where kind='RESERVE' and id=:id", operation))
            .isEqualTo(1L);
        assertThat(value("select count(*) from coin_ledger_entries where operation_id=:id", operation)).isEqualTo(1L);
    }

    @Test
    void concurrentReleaseRepeatsReturnTheSameResultAndCreateOneLedgerEntry() throws Exception {
        createWallet(30);
        UUID hold = UUID.fromString(service.reserve(operation, user, challenge, 10).getHoldId());
        UUID release = UUID.randomUUID();
        var responses = runConcurrently(
            () -> releaseService.release(release, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED));

        assertThat(responses.get(0).getOutcome()).isEqualTo(ReleaseOutcome.RELEASED);
        assertThat(responses.get(1)).isEqualTo(responses.get(0));
        assertBalances(30, 0);
        assertThat(value("select status from coin_holds where id=:id", hold)).isEqualTo("RELEASED");
        assertThat(value("select count(*) from coin_stake_operations where kind='RELEASE' and id=:id", release))
            .isEqualTo(1L);
        assertThat(value("select count(*) from coin_ledger_entries where operation_id=:id", release)).isEqualTo(1L);
    }

    @Test
    void releasesHoldAndReturnsSavedResultOnRepeat() {
        createWallet(30);
        UUID hold = UUID.fromString(service.reserve(operation, user, challenge, 10).getHoldId());
        UUID release = UUID.randomUUID();
        var response = releaseService.release(release, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED);
        assertThat(response.getOutcome()).isEqualTo(ReleaseOutcome.RELEASED);
        assertThat(response.getReleaseOperationId()).isEqualTo(release.toString());
        assertThat(response.getHoldId()).isEqualTo(hold.toString());
        assertThat(releaseService.release(release, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED)).isEqualTo(response);
        assertThatThrownBy(() -> releaseService.release(release, hold, challenge, ReleaseReason.CHALLENGE_CANCELLED))
            .isInstanceOf(StakeOperationConflictException.class);
        assertThatThrownBy(() -> releaseService.release(UUID.randomUUID(), hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED))
            .isInstanceOf(StakeHoldNotReleasableException.class);
        assertBalances(30, 0);
        assertThat(value("select status from coin_holds where id=:id", hold)).isEqualTo("RELEASED");
        assertThat(value("select count(*) from coin_stake_operations where kind='RELEASE' and id=:id", release)).isEqualTo(1L);
        assertThat(value("""
            select count(*) from coin_ledger_entries where operation_id=:id
            and entry_type='CHALLENGE_STAKE_RELEASE' and available_delta=10 and locked_delta=-10
            """, release)).isEqualTo(1L);
    }

    @Test
    void replayOfPreviousJoinAndRefundLeavesNewReservationIntact() {
        createWallet(30);
        ReserveCoinsForParticipationResponse first = service.reserve(operation, user, challenge, 10);
        UUID firstHold = UUID.fromString(first.getHoldId());
        UUID refundId = UUID.randomUUID();
        ReleaseReservedCoinsResponse refund = releaseService.release(
            refundId, firstHold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED);

        ReserveCoinsForParticipationResponse second = service.reserve(UUID.randomUUID(), user, challenge, 10);
        assertThat(second.getOutcome()).isEqualTo(RESERVED);
        assertThat(second.getHoldId()).isNotEqualTo(first.getHoldId());

        assertThat(service.reserve(operation, user, challenge, 10)).isEqualTo(first);
        assertThat(releaseService.release(refundId, firstHold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED))
            .isEqualTo(refund);
        assertBalances(20, 10);
        assertThat(value("select status from coin_holds where id=:id", firstHold)).isEqualTo("RELEASED");
        assertThat(value("select status from coin_holds where id=:id", UUID.fromString(second.getHoldId())))
            .isEqualTo("ACTIVE");
        assertThat(value("select count(*) from coin_ledger_entries where challenge_id=:id", challenge)).isEqualTo(3L);
    }

    @Test
    void cancelledGroupReturnsBothStakesOnceAndKeepsAuthorsOtherHold() {
        UUID player = UUID.randomUUID();
        createWallet(200);
        update("insert into coin_wallets(user_id,available_balance) values (:id,130)", player);
        UUID otherHold = UUID.fromString(service.reserve(UUID.randomUUID(), user, UUID.randomUUID(), 40).getHoldId());
        UUID authorHold = UUID.fromString(service.reserve(operation, user, challenge, 100).getHoldId());
        UUID playerHold = UUID.fromString(service.reserve(UUID.randomUUID(), player, challenge, 100).getHoldId());
        assertBalances(60, 140);
        assertBalances(player, 30, 100);

        assertCancelledStakeReturnedOnce(authorHold);
        assertBalances(160, 40);
        assertBalances(player, 30, 100);
        assertCancelledStakeReturnedOnce(playerHold);
        assertBalances(player, 130, 0);
        assertBalances(160, 40);
        assertThat(value("select status from coin_holds where id=:id", otherHold)).isEqualTo("ACTIVE");
    }

    private void assertCancelledStakeReturnedOnce(UUID hold) {
        UUID refund = UUID.randomUUID();
        ReleaseReservedCoinsResponse response = releaseService.release(refund, hold, challenge, ReleaseReason.CHALLENGE_CANCELLED);
        assertThat(response.getOutcome()).isEqualTo(ReleaseOutcome.RELEASED);
        assertThat(response.getHoldId()).isEqualTo(hold.toString());
        assertThat(response.getReleaseOperationId()).isEqualTo(refund.toString());
        assertThat(releaseService.release(refund, hold, challenge, ReleaseReason.CHALLENGE_CANCELLED)).isEqualTo(response);
        assertThat(value("select status from coin_holds where id=:id", hold)).isEqualTo("RELEASED");
        assertThat(value("select count(*) from coin_stake_operations where kind='RELEASE' and id=:id", refund)).isEqualTo(1L);
        assertThat(value("""
            select count(*) from coin_ledger_entries where operation_id=:id and entry_type='CHALLENGE_STAKE_RELEASE'
                and available_delta=100 and locked_delta=-100
            """, refund)).isEqualTo(1L);
    }

    @Test
    void rejectsWrongChallengeAndUnknownHold() {
        createWallet(30);
        UUID hold = UUID.fromString(service.reserve(operation, user, challenge, 10).getHoldId());
        assertThatThrownBy(() -> releaseService.release(UUID.randomUUID(), hold, UUID.randomUUID(), ReleaseReason.JOIN_NOT_CONFIRMED))
            .isInstanceOf(StakeHoldChallengeMismatchException.class);
        assertThatThrownBy(() -> releaseService.release(UUID.randomUUID(), UUID.randomUUID(), challenge, ReleaseReason.JOIN_NOT_CONFIRMED))
            .isInstanceOf(StakeHoldNotFoundException.class);
        assertBalances(20, 10);
        assertThat(value("select status from coin_holds where id=:id", hold)).isEqualTo("ACTIVE");
    }

    @Test
    void failedReleaseLedgerInsertRollsBackReturn() {
        createWallet(30);
        UUID hold = UUID.fromString(service.reserve(operation, user, challenge, 10).getHoldId());
        UUID release = UUID.randomUUID();
        transactions.executeWithoutResult(tx -> db.createNativeQuery("""
            insert into coin_ledger_entries(id,user_id,operation_id,entry_index,entry_type,available_delta,locked_delta,created_at)
            values (gen_random_uuid(),:user,:op,0,'ADMIN_ADJUSTMENT',1,0,now())
            """).setParameter("user", user).setParameter("op", release).executeUpdate());
        assertThatThrownBy(() -> releaseService.release(release, hold, challenge, ReleaseReason.JOIN_NOT_CONFIRMED))
            .isInstanceOf(DataIntegrityViolationException.class);
        assertBalances(20, 10);
        assertThat(value("select status from coin_holds where id=:id", hold)).isEqualTo("ACTIVE");
        assertThat(value("select count(*) from coin_stake_operations where kind='RELEASE' and id=:id", release)).isEqualTo(0L);
    }

    @Test
    void reservesOnceAndRejectsAnotherActiveHold() {
        createWallet(30);
        var response = service.reserve(operation, user, challenge, 10);
        assertThat(response.getOutcome()).isEqualTo(RESERVED);
        assertThat(response.getJoinOperationId()).isEqualTo(operation.toString());
        assertThat(value("select id from coin_holds where challenge_id=:id and status='ACTIVE' and amount=10", challenge))
                .isEqualTo(UUID.fromString(response.getHoldId()));
        assertThat(value("select state from coin_stake_sets where challenge_id=:id", challenge)).isEqualTo("OPEN");
        assertThat(service.reserve(operation, user, challenge, 10)).isEqualTo(response);
        assertThatThrownBy(() -> service.reserve(operation, user, challenge, 11))
                .isInstanceOf(StakeOperationConflictException.class);
        UUID second = UUID.randomUUID();
        var rejected = service.reserve(second, user, challenge, 10);
        assertThat(rejected.getOutcome()).isEqualTo(ACTIVE_HOLD_EXISTS);
        assertThat(rejected.hasHoldId()).isFalse();
        assertThat(service.reserve(second, user, challenge, 10)).isEqualTo(rejected);
        assertThat(value("select count(*) from coin_stake_operations where challenge_id=:id", challenge)).isEqualTo(2L);
        assertThat(value("select count(*) from coin_ledger_entries where challenge_id=:id", challenge)).isEqualTo(1L);
        assertThat(value("""
                select operation_id from coin_ledger_entries where challenge_id=:id
                and entry_type='CHALLENGE_STAKE_LOCK' and available_delta=-10 and locked_delta=10
                """, challenge)).isEqualTo(operation);
        assertBalances(20, 10);
    }

    @Test
    void insufficientFundsKeepsOnlyTheResultEvenAfterTopUp() {
        createWallet(7);
        var response = service.reserve(operation, user, challenge, 10);
        assertThat(response.getOutcome()).isEqualTo(INSUFFICIENT_FUNDS);
        assertThat(response.hasHoldId()).isFalse();
        assertBalances(7, 0);
        update("update coin_wallets set available_balance=30 where user_id=:id", user);
        assertThat(service.reserve(operation, user, challenge, 10)).isEqualTo(response);
        assertBalances(30, 0);
        assertThat(value("select count(*) from coin_stake_sets where challenge_id=:id", challenge)).isEqualTo(0L);
        assertThat(value("select count(*) from coin_holds where challenge_id=:id", challenge)).isEqualTo(0L);
        assertThat(value("select count(*) from coin_ledger_entries where challenge_id=:id", challenge)).isEqualTo(0L);
    }

    @Test
    void closedSetRejectsNewReserve() {
        createWallet(30);
        update("""
                insert into coin_stake_sets(challenge_id,state,set_version,digest)
                values (:id,'SEALED',1,decode(repeat('00',32),'hex'))
                """, challenge);
        assertThatThrownBy(() -> service.reserve(operation, user, challenge, 10))
                .isInstanceOf(StakeSetClosedException.class);
        assertBalances(30, 0);
    }

    @Test
    void failedLedgerInsertRollsBackReservation() {
        createWallet(30);
        transactions.executeWithoutResult(tx -> db.createNativeQuery("""
                insert into coin_ledger_entries(id,user_id,operation_id,entry_index,entry_type,available_delta,locked_delta,created_at)
                values (gen_random_uuid(),:user,:op,0,'ADMIN_ADJUSTMENT',1,0,now())
                """).setParameter("user", user).setParameter("op", operation).executeUpdate());
        assertThatThrownBy(() -> service.reserve(operation, user, challenge, 10))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertBalances(30, 0);
        assertThat(value("select count(*) from coin_stake_sets where challenge_id=:id", challenge)).isEqualTo(0L);
        assertThat(value("select count(*) from coin_holds where challenge_id=:id", challenge)).isEqualTo(0L);
        assertThat(value("select count(*) from coin_stake_operations where challenge_id=:id", challenge)).isEqualTo(0L);
    }

    private void createWallet(long balance) {
        transactions.executeWithoutResult(tx -> db.createNativeQuery("""
                insert into coin_wallets(user_id,available_balance) values (:user,:balance)
                """).setParameter("user", user).setParameter("balance", balance).executeUpdate());
    }

    private <T> List<T> runConcurrently(Callable<T> command) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<T> task = () -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting for concurrent start");
                }
                return command.call();
            };
            var first = executor.submit(task);
            var second = executor.submit(task);
            boolean bothReady = ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            assertThat(bothReady).isTrue();
            return List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
        }
    }

    private void assertBalances(long available, long locked) {
        assertBalances(user, available, locked);
    }

    private void assertBalances(UUID owner, long available, long locked) {
        assertThat(value("select available_balance from coin_wallets where user_id=:id", owner)).isEqualTo(available);
        assertThat(value("select locked_balance from coin_wallets where user_id=:id", owner)).isEqualTo(locked);
    }

    private Object value(String sql, UUID id) {
        return db.createNativeQuery(sql).setParameter("id", id).getSingleResult();
    }

    private void update(String sql, UUID id) {
        transactions.executeWithoutResult(tx -> db.createNativeQuery(sql).setParameter("id", id).executeUpdate());
    }
}
