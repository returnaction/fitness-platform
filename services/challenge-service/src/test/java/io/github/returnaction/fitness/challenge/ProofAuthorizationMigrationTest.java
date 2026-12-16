package io.github.returnaction.fitness.challenge;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Обновление 007 и 008 с выданным разрешением и просроченным заданием второго участника. */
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
            DriverManagerDataSource dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
            JdbcClient jdbc = JdbcClient.create(dataSource);
            var contexts = new Contexts();
            var labels = new LabelExpression();
            try (var migrations = new Liquibase("db/changelog/db.changelog-master.yaml", resources, database)) {
                migrations.update(7, contexts, labels);
                try (Connection fixture = dataSource.getConnection()) {
                    ScriptUtils.executeSqlScript(fixture, new ClassPathResource("migration/proof-task.sql"));
                }
                assertThat(jdbc.sql("SELECT to_regclass('challenge_proof_authorizations') IS NULL")
                    .query(Boolean.class).single()).isTrue();

                migrations.update(1, contexts, labels);
                verifySchema(jdbc);
                jdbc.sql("""
                    UPDATE challenge_days SET opens_at = now() - interval '26 hours',
                        deadline_at = now() - interval '2 hours'
                    """).update();
                String authorization = jdbc.sql("""
                    INSERT INTO challenge_proof_authorizations
                        (id, operation_id, submission_id, participant_id, task_id,
                         upload_started_at, task_deadline_at, upload_deadline_at)
                    SELECT gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), p.id, t.id,
                           d.opens_at, d.deadline_at, d.deadline_at + interval '1 hour'
                    FROM challenge_participants p
                    JOIN challenge_days d ON d.challenge_id = p.challenge_id
                    JOIN challenge_tasks t ON t.challenge_day_id = d.id
                    WHERE p.join_sequence = 1
                    RETURNING id::text
                    """).query(String.class).single();

                migrations.update(contexts, labels);
                assertThat(jdbc.sql("""
                    SELECT s.status || '/' || p.status
                    FROM participant_task_states s JOIN challenge_participants p ON p.id = s.participant_id
                    ORDER BY p.join_sequence
                    """).query(String.class).list()).containsExactly("UNDER_REVIEW/ACTIVE", "FAILED/ELIMINATED");
                assertThat(jdbc.sql("""
                    SELECT p.eliminated_day_id = t.challenge_day_id
                    FROM participant_task_states s JOIN challenge_participants p ON p.id = s.participant_id
                    JOIN challenge_tasks t ON t.id = s.task_id WHERE p.join_sequence = 2
                    """).query(Boolean.class).single()).isTrue();
                migrations.update(contexts, labels);
                assertThat(jdbc.sql("SELECT count(*) FROM participant_task_states")
                    .query(Integer.class).single()).isEqualTo(2);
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
