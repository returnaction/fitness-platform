package io.github.returnaction.fitness.coins.stake;

import static io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome.*;
import static org.assertj.core.api.Assertions.*;

import io.github.returnaction.fitness.coins.stake.exception.StakeOperationConflictException;
import io.github.returnaction.fitness.coins.stake.exception.StakeSetClosedException;
import io.github.returnaction.fitness.coins.stake.service.StakeReservationService;
import io.github.returnaction.fitness.coins.wallet.grpc.SecureGrpcServer;
import jakarta.persistence.EntityManager;
import java.util.UUID;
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
    @Autowired EntityManager db;
    @Autowired TransactionTemplate transactions;

    private final UUID user = UUID.randomUUID();
    private final UUID challenge = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();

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

    private void assertBalances(long available, long locked) {
        assertThat(value("select available_balance from coin_wallets where user_id=:id", user)).isEqualTo(available);
        assertThat(value("select locked_balance from coin_wallets where user_id=:id", user)).isEqualTo(locked);
    }

    private Object value(String sql, UUID id) {
        return db.createNativeQuery(sql).setParameter("id", id).getSingleResult();
    }

    private void update(String sql, UUID id) {
        transactions.executeWithoutResult(tx -> db.createNativeQuery(sql).setParameter("id", id).executeUpdate());
    }
}
