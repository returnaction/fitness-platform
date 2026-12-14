package io.github.returnaction.fitness.challenge;

import static org.assertj.core.api.Assertions.assertThat;

import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Обновление заполненной схемы 007 и повторный запуск с выданным разрешением. */
@Testcontainers
class ProofAuthorizationMigrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Test
    void upgradesPublishedProgramAndKeepsAuthorizationOnRestart() throws Exception {
        try (var connection = POSTGRES.createConnection("");
             var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            var jdbc = JdbcClient.create(new SingleConnectionDataSource(connection, true));
            var contexts = new Contexts();
            var labels = new LabelExpression();
            try (var migrations = new Liquibase("db/changelog/db.changelog-master.yaml", resources, database)) {
                migrations.update(7, contexts, labels);
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("migration/proof-task.sql"));
                connection.commit();
                assertThat(jdbc.sql("SELECT to_regclass('challenge_proof_authorizations') IS NULL")
                    .query(Boolean.class).single()).isTrue();

                migrations.update(contexts, labels);
                verifySchema(jdbc);
                String authorization = jdbc.sql("""
                    INSERT INTO challenge_proof_authorizations
                        (id, operation_id, submission_id, participant_id, task_id,
                         upload_started_at, task_deadline_at, upload_deadline_at)
                    SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), p.id, t.id,
                           now(), d.deadline_at, d.deadline_at + interval '1 hour'
                    FROM challenge_participants p
                    JOIN challenge_days d ON d.challenge_id = p.challenge_id
                    JOIN challenge_tasks t ON t.challenge_day_id = d.id
                    WHERE p.join_sequence = 1
                    RETURNING id::text
                    """).query(String.class).single();
                connection.commit();

                migrations.update(contexts, labels);
                assertThat(jdbc.sql("SELECT id::text FROM challenge_proof_authorizations")
                    .query(String.class).list()).containsExactly(authorization);
                assertThat(jdbc.sql("SELECT count(*) FROM databasechangelog WHERE id LIKE '008-%'")
                    .query(Integer.class).single()).isOne();
            }
        }
    }

    private static void verifySchema(JdbcClient jdbc) {
        assertThat(jdbc.sql("""
            SELECT attname || ' ' || typname || ' ' || attnotnull::text
            FROM pg_attribute JOIN pg_type ON atttypid = pg_type.oid
            WHERE attrelid = 'challenge_proof_authorizations'::regclass AND attnum > 0
            """).query(String.class).list()).containsExactlyInAnyOrder(
                "id uuid true", "operation_id uuid true", "submission_id uuid true",
                "participant_id uuid true", "task_id uuid true", "upload_started_at timestamptz true",
                "task_deadline_at timestamptz true", "upload_deadline_at timestamptz true");
        assertThat(jdbc.sql("""
            SELECT pg_get_constraintdef(oid) FROM pg_constraint
            WHERE conrelid = 'challenge_proof_authorizations'::regclass AND convalidated
            """).query(String.class).list()).containsExactlyInAnyOrder(
                "PRIMARY KEY (id)", "UNIQUE (operation_id)", "UNIQUE (submission_id)",
                "UNIQUE (participant_id, task_id)",
                "FOREIGN KEY (participant_id) REFERENCES challenge_participants(id)",
                "FOREIGN KEY (task_id) REFERENCES challenge_tasks(id)",
                "CHECK ((upload_started_at < task_deadline_at))",
                "CHECK ((upload_deadline_at > task_deadline_at))");
        assertThat(jdbc.sql("""
            SELECT count(*) FROM pg_index WHERE indrelid = 'challenge_proof_authorizations'::regclass
            """).query(Integer.class).single()).isEqualTo(4);
        assertThat(jdbc.sql("""
            SELECT count(*) FROM pg_description WHERE objoid = 'challenge_proof_authorizations'::regclass
                AND classoid = 'pg_class'::regclass AND description ~ '[А-Яа-яЁё]'
            """).query(Integer.class).single()).isEqualTo(9);
    }
}
