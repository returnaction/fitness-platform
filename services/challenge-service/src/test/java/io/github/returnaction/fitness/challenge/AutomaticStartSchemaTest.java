package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.start.configuration.ChallengeStartLockConfiguration;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import javax.sql.DataSource;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertTrue;

@Testcontainers
class AutomaticStartSchemaTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void freshChangelogEnforcesRefundStatesAndSupportsSharedLocks() throws Exception {
        verifyFreshDatabase(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    static void verifyFreshDatabase(DataSource dataSource) throws Exception {
        try (var connection = dataSource.getConnection();
             var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var migrations = new Liquibase("db/changelog/db.changelog-master.yaml", resources, database)) {
                migrations.update(new Contexts(), new LabelExpression());
            }
        }
        try (var connection = dataSource.getConnection(); var sql = connection.createStatement();
             var fixture = Objects.requireNonNull(AutomaticStartSchemaTest.class
                 .getResourceAsStream("/migration/verify-automatic-start.sql"))) {
            sql.execute(new String(fixture.readAllBytes(), StandardCharsets.UTF_8));
        }
        verifySharedLock(dataSource);
    }

    private static void verifySharedLock(DataSource dataSource) {
        var config = new ChallengeStartLockConfiguration();
        var first = config.challengeLockProvider(dataSource);
        var second = config.challengeLockProvider(dataSource);
        var lock = new LockConfiguration(Instant.now(), "schema-test", Duration.ofMinutes(1), Duration.ZERO);
        var held = first.lock(lock).orElseThrow();
        try {
            assertTrue(second.lock(lock).isEmpty(), "Second provider acquired a held lock");
        } finally {
            held.unlock();
        }
        second.lock(lock).orElseThrow().unlock();
    }
}
