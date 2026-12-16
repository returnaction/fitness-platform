package io.github.returnaction.fitness.videoproof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет физическую схему и конфликты записей непосредственно в PostgreSQL. */
@Testcontainers
class VideoProofSchemaTest {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("video_proof_schema_test");

    @BeforeAll
    static void applyToEmptyDatabase() throws Exception {
        migrate("public", MASTER);
    }

    private static void migrate(String schema, String changelog) throws Exception {
        try (Connection connection = POSTGRES.createConnection("");
             ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor()) {
            connection.setSchema(schema);
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(changelog, resources, database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    @Test
    void upgradePreservesUploadedSubmissionAndItsParts() throws Exception {
        // Отдельная схема в том же контейнере оставляет чистую установку в public независимой от обновления.
        try (Connection connection = POSTGRES.createConnection(""); Statement sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA upgrade");
            connection.setSchema("upgrade");
            migrate("upgrade", "db/changelog/changes/001-create-video-proof.yaml");
            assertEquals(List.of("001-create-video-proof"), rows(sql, "SELECT id FROM databasechangelog"));
            insertAttempt(connection, registerDevice(connection), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
            sql.execute(resource("uploaded-submission.sql"));
            String snapshot = """
                    SELECT row_to_json(s)::text || row_to_json(p)::text
                    FROM video_submissions s JOIN video_parts p ON p.submission_id = s.id
                    WHERE s.state = 'UPLOADED' ORDER BY p.part_number
                    """;
            List<String> before = rows(sql, snapshot);
            assertEquals(2, before.size());
            migrate("upgrade", MASTER);
            assertEquals(List.of("001-create-video-proof", "002-video-processing", "003-video-proof-outbox"),
                    rows(sql, "SELECT id FROM databasechangelog ORDER BY orderexecuted"));
            assertEquals(before, rows(sql, snapshot));
            assertEquals(List.of(), rows(sql, "SELECT id FROM video_processing_jobs UNION ALL SELECT id FROM video_assets"));
        }
    }

    @Test
    void backfillsOnlyConfirmedLateUploadOnce() throws Exception {
        try (Connection connection = POSTGRES.createConnection(""); Statement sql = connection.createStatement()) {
            sql.execute("CREATE SCHEMA late_upload");
            connection.setSchema("late_upload");
            migrate("late_upload", "db/changelog/changes/001-create-video-proof.yaml");
            migrate("late_upload", "db/changelog/changes/002-video-processing.yaml");
            for (int i = 0; i < 2; i++) {
                insertAttempt(connection, registerDevice(connection), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
            }
            sql.execute(resource("failed-submissions.sql"));
            migrate("late_upload", MASTER);
            List<String> ids = rows(sql, "select event_id from video_proof_outbox");
            assertEquals(1, ids.size());
            assertEquals(List.of("UPLOAD_DEADLINE_PASSED"), rows(sql, """
                select o.payload ->> 'failureCode' from video_proof_outbox o
                  join video_submissions s on s.id = o.aggregate_id
                 where o.event_type = 'video.upload_failed' and o.published_at is null and o.created_at = s.failed_at
                   and o.payload ->> 'authorizationId' = s.authorization_id::text
                   and o.payload ->> 'taskId' = s.task_id::text and o.payload ->> 'submissionId' = s.id::text
                """));
            migrate("late_upload", MASTER);
            assertEquals(ids, rows(sql, "select event_id from video_proof_outbox"));
        }
    }

    @Test
    void secondMigrationPreservesHistoryTablesAndData() throws Exception {
        try (Connection connection = POSTGRES.createConnection(""); Statement sql = connection.createStatement()) {
            UUID device = registerDevice(connection);
            String history = "SELECT row_to_json(d)::text FROM databasechangelog d ORDER BY orderexecuted";
            String tables = "SELECT oid::text FROM pg_class WHERE relnamespace = 'public'::regnamespace "
                    + "AND relkind = 'r' ORDER BY oid";
            List<String> applied = rows(sql, history);
            List<String> originalTables = rows(sql, tables);
            assertFalse(applied.isEmpty());
            migrate("public", MASTER);
            assertEquals(applied, rows(sql, history));
            assertEquals(originalTables, rows(sql, tables));
            assertTrue(rows(sql, "SELECT id FROM trusted_capture_devices").contains(device.toString()));
        }
    }

    @Test
    void columnsNullabilityCommentsAndIndexesMatchSpecification() throws Exception {
        try (Connection connection = POSTGRES.createConnection(""); Statement sql = connection.createStatement()) {
            List<String> columns = rows(sql, """
                    SELECT c.relname || '.' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
                           || CASE WHEN a.attnotnull THEN '' ELSE '?' END
                    FROM pg_class c JOIN pg_attribute a ON c.oid = a.attrelid
                    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'r'
                      AND c.relname NOT IN ('databasechangelog','databasechangeloglock')
                      AND a.attnum > 0 AND NOT a.attisdropped
                    """);
            assertEquals(resource("columns.txt").lines().sorted().toList(), columns.stream().sorted().toList());
            assertEquals(List.of("video_assets", "video_processing_jobs"), rows(sql, """
                    SELECT conrelid::regclass::text FROM pg_constraint
                    WHERE conrelid IN ('video_assets'::regclass, 'video_processing_jobs'::regclass)
                      AND contype = 'f' AND confrelid = 'video_submissions'::regclass AND confdeltype = 'r'
                    ORDER BY 1
                    """));
            assertEquals(List.of(), rows(sql, """
                    SELECT c.relname || '.' || a.attname
                    FROM pg_class c JOIN pg_attribute a ON c.oid = a.attrelid
                    WHERE c.relnamespace = 'public'::regnamespace AND c.relkind = 'r'
                      AND c.relname NOT IN ('databasechangelog','databasechangeloglock')
                      AND a.attnum > 0 AND NOT a.attisdropped
                      AND (coalesce(obj_description(c.oid, 'pg_class'), '') !~ '[А-Яа-яЁё]'
                        OR coalesce(col_description(c.oid, a.attnum), '') !~ '[А-Яа-яЁё]')
                    """));
            // Outbox добавляет PK, частичную уникальность готовности и индекс неподтверждённых событий.
            assertEquals(List.of("26|10|13|2|1"), rows(sql, """
                    SELECT concat_ws('|', count(*), count(*) FILTER (WHERE i.indisprimary),
                           count(*) FILTER (WHERE k.contype = 'u'),
                           count(*) FILTER (WHERE i.indisunique AND i.indpred IS NOT NULL),
                           count(*) FILTER (WHERE NOT i.indisunique))
                    FROM pg_index i JOIN pg_class c ON c.oid = i.indrelid
                    LEFT JOIN pg_constraint k ON k.conindid = i.indexrelid AND k.contype = 'u'
                    WHERE c.relnamespace = 'public'::regnamespace
                      AND c.relname NOT IN ('databasechangelog','databasechangeloglock')
                    """));
        }
    }

    private static String resource(String name) throws Exception {
        try (InputStream stream = Objects.requireNonNull(
                VideoProofSchemaTest.class.getResourceAsStream("/migration/" + name))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> rows(Statement sql, String query) throws SQLException {
        List<String> values = new ArrayList<>();
        try (ResultSet result = sql.executeQuery(query)) {
            while (result.next()) {
                values.add(result.getString(1));
            }
        }
        return values;
    }

    private static UUID registerDevice(Connection connection) throws SQLException {
        try (Statement sql = connection.createStatement();
             ResultSet result = sql.executeQuery("""
                     INSERT INTO trusted_capture_devices
                         (id, user_id, public_key, key_fingerprint, status, attestation_mode, created_at)
                     VALUES (gen_random_uuid(), gen_random_uuid(), 'test', sha256(uuid_send(gen_random_uuid())),
                             'ACTIVE', 'LOCAL', now()) RETURNING id
                     """)) {
            result.next();
            return result.getObject(1, UUID.class);
        }
    }

    // Разные ключи старта конфликтуют по активной попытке. При разных заданиях конфликтует сам ключ.
    @ParameterizedTest(name = "sameTask={0}, commit={1}")
    @CsvSource({"true,true", "true,false", "false,true", "false,false"})
    void concurrentStartsWaitForCommitOrRollback(boolean sameTask, boolean commit) throws Exception {
        try (Connection first = POSTGRES.createConnection("");
             Connection second = POSTGRES.createConnection("");
             ExecutorService worker = Executors.newSingleThreadExecutor()) {
            UUID device = registerDevice(first);
            UUID challenge = UUID.randomUUID();
            UUID task = UUID.randomUUID();
            UUID operation = UUID.randomUUID();
            UUID otherTask = sameTask ? task : UUID.randomUUID();
            UUID otherOperation = sameTask ? UUID.randomUUID() : operation;
            int waiter;
            try (Statement sql = second.createStatement()) {
                sql.execute("SET lock_timeout = '10s'");
                waiter = Integer.parseInt(rows(sql, "SELECT pg_backend_pid()").getFirst());
            }
            first.setAutoCommit(false);
            try {
                insertAttempt(first, device, challenge, task, operation);
                Future<String> outcome = worker.submit(() -> {
                    try {
                        insertAttempt(second, device, challenge, otherTask, otherOperation);
                        return "inserted";
                    } catch (SQLException conflict) {
                        return conflict.getSQLState();
                    }
                });
                awaitBlockedWriter(first, waiter);
                if (commit) {
                    first.commit();
                } else {
                    first.rollback();
                }
                assertEquals(commit ? "23505" : "inserted", outcome.get(12, TimeUnit.SECONDS));
                assertSingleWinner(first, device, commit ? task : otherTask, commit ? operation : otherOperation);
            } finally {
                first.rollback();
            }
        }
    }

    private static void assertSingleWinner(Connection connection, UUID device, UUID task, UUID operation)
            throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT task_id, start_operation_id FROM video_capture_attempts WHERE device_id = ?")) {
            select.setObject(1, device);
            try (ResultSet result = select.executeQuery()) {
                assertTrue(result.next());
                assertEquals(task, result.getObject(1, UUID.class));
                assertEquals(operation, result.getObject(2, UUID.class));
                assertFalse(result.next());
            }
        }
    }

    private static void insertAttempt(Connection connection, UUID device, UUID challenge, UUID task, UUID operation)
            throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO video_capture_attempts
                    (id, user_id, challenge_id, task_id, device_id, start_operation_id, state,
                     max_duration_seconds, fragment_duration_seconds, capture_settings,
                     task_deadline_at, last_activity_at, version, created_at, updated_at)
                SELECT gen_random_uuid(), user_id, ?, ?, id, ?, 'AUTHORIZED',
                       600, 10, '{}', now() + interval '1 hour', now(), 1, now(), now()
                FROM trusted_capture_devices WHERE id = ?
                """)) {
            insert.setObject(1, challenge);
            insert.setObject(2, task);
            insert.setObject(3, operation);
            insert.setObject(4, device);
            assertEquals(1, insert.executeUpdate());
        }
    }

    // Дожидаемся реального ожидания блокировки вторым соединением до завершения первой транзакции.
    private static void awaitBlockedWriter(Connection first, int waiter) throws Exception {
        try (PreparedStatement blocked = first.prepareStatement("SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))")) {
            blocked.setInt(1, waiter);
            long start = System.nanoTime();
            while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                try (ResultSet result = blocked.executeQuery()) {
                    result.next();
                    if (result.getBoolean(1)) {
                        return;
                    }
                }
                Thread.sleep(10);
            }
            throw new AssertionError("Second writer did not wait for the active attempt");
        }
    }
}
