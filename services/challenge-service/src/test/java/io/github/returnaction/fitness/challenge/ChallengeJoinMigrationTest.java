package io.github.returnaction.fitness.challenge;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers
class ChallengeJoinMigrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void upgradesPublicationSchemaAndEnforcesJoinConstraints() throws Exception {
        try (var winner = POSTGRES.createConnection(""); var contender = POSTGRES.createConnection("")) {
            verifyUpgrade(winner, contender);
        }
    }

    static void verifyUpgrade(Connection winner, Connection contender) throws Exception {
        var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(winner));
        try (var resources = new ClassLoaderResourceAccessor();
             var migrations = new Liquibase("db/changelog/db.changelog-master.yaml", resources, database);
             var sql = winner.createStatement()) {
            var contexts = new Contexts();
            var labels = new LabelExpression();
            migrations.update(5, contexts, labels);
            executeFixture(sql, "publication-before-join.sql");
            winner.commit();
            migrations.update(1, contexts, labels);
            executeFixture(sql, "reservations-before-reconciliation.sql");
            winner.commit();
            migrations.update(contexts, labels);
            executeFixture(sql, "verify-reservation-reconciliation.sql");
            executeFixture(sql, "verify-join-operations.sql");
            winner.commit();
            verifyConcurrentAttempts(winner, contender);
        }
    }

    private static void executeFixture(Statement sql, String name) throws Exception {
        try (var input = Objects.requireNonNull(ChallengeJoinMigrationTest.class.getResourceAsStream("/migration/" + name))) {
            sql.execute(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static void verifyConcurrentAttempts(Connection winner, Connection contender) throws Exception {
        String insert = """
            INSERT INTO challenge_join_operations (user_id, challenge_id, idempotency_key, amount)
            SELECT '00000000-0000-4000-8000-000000000024', challenge_id, gen_random_uuid(), 10
            FROM challenge_creation_operations
            """;
        winner.setAutoCommit(false);
        try (var first = winner.createStatement(); var second = contender.createStatement();
             var executor = Executors.newSingleThreadExecutor()) {
            second.setQueryTimeout(15);
            int contenderPid;
            try (var pid = second.executeQuery("SELECT pg_backend_pid()")) {
                assertTrue(pid.next());
                contenderPid = pid.getInt(1);
            }
            assertEquals(1, first.executeUpdate(insert));
            var conflict = executor.submit(() -> assertThrows(SQLException.class, () -> second.executeUpdate(insert)));
            try (var blocked = winner.prepareStatement("SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))")) {
                blocked.setInt(1, contenderPid);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (true) {
                    try (var result = blocked.executeQuery()) {
                        assertTrue(result.next());
                        if (result.getBoolean(1)) {
                            break;
                        }
                    }
                    assertTrue(System.nanoTime() < deadline, "Second INSERT never waited for the first transaction");
                    Thread.sleep(20);
                }
            }
            winner.commit();
            assertEquals("23505", conflict.get(5, TimeUnit.SECONDS).getSQLState());
        }
    }
}
