package io.github.returnaction.fitness.videoproof.processing;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.confirmParts;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingFixtures.pendingJob;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.processing.scheduler.ProcessingScheduler;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingJobTransactions;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/** Запускается через local/video-processing/verify.py с отдельными MinIO и медиаконтейнером. */
@EnabledIfEnvironmentVariable(named = "VIDEO_STAND_031", matches = ".+")
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = {TaskScheduler.class, ChallengeAccessClient.class})
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest
class ProcessingStandIntegrationTest {
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final Path ROOT = Path.of(System.getenv().getOrDefault("VIDEO_STAND_031", ""));
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    @Container
    static final GenericContainer<?> RABBIT = new GenericContainer<>("rabbitmq:4.2.5-alpine")
        .withEnv("RABBITMQ_DEFAULT_USER", "video-proof")
        .withEnv("RABBITMQ_DEFAULT_PASS", PASSWORD)
        .withCopyFileToContainer(MountableFile.forHostPath("../../local/video-processing/advanced.config"),
            "/etc/rabbitmq/advanced.config")
        .withExposedPorts(5672);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getFirstMappedPort);
        registry.add("spring.rabbitmq.password", () -> PASSWORD);
        registry.add("video-proof.processing.job-timeout", () -> "10s");
        registry.add("video-proof.processing.work-dir", () -> ROOT.resolve("work").toString());
        registry.add("video-proof.processing.access-key-file", () -> ROOT.resolve("video-processing-access-key").toString());
        registry.add("video-proof.processing.secret-key-file", () -> ROOT.resolve("video-processing-secret-key").toString());
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ProcessingScheduler processingScheduler;
    @Autowired
    private ProcessingJobTransactions processingJobTransactions;

    @Test
    void resumesAfterContainerOutageAndRecoversNewestStoredVersions() throws IOException {
        JsonMapper mapper = JsonMapper.builder().build();
        Fixture[] fixtures = mapper.readValue(ROOT.resolve("fixtures.json").toFile(), Fixture[].class);
        UUID first = prepare(fixtures[0]);
        processingScheduler.recover();
        processingScheduler.dispatch();
        await().atMost(Duration.ofSeconds(25)).untilAsserted(() -> checkState(first, "RETRY_WAIT", 1));
        assertThat(Files.exists(ROOT.resolve("work/in/request.json"))).isTrue();
        due(first);
        processingScheduler.recover();
        processingScheduler.dispatch();
        checkState(first, "RETRY_WAIT", 1);
        Files.createFile(ROOT.resolve("resume"));
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            processingScheduler.recover();
            processingScheduler.dispatch();
            checkState(first, "SUCCEEDED", 2);
        });
        checkAsset(first, 2);
        recoverExisting(fixtures[1], 2);
        recoverExisting(fixtures[2], 5);
        assertThat(jdbc.queryForObject("select count(*) from video_assets", Integer.class)).isEqualTo(3);
        verifyNoSpace(fixtures[3], fixtures[4], fixtures[5], fixtures[6]);
        var assets = jdbc.queryForList("select object_key, object_version from video_assets");
        assertThat(assets).hasSize(4);
        mapper.writeValue(ROOT.resolve("assets.json").toFile(), assets);
    }

    /** После двух немедленных отказов и одного позднего ответа очередь продолжает обработку. */
    private void verifyNoSpace(Fixture s3, Fixture partial, Fixture renamed, Fixture healthy) throws IOException {
        signalAndWait("set-quota", "quota-ready");
        dispatchAndCheckBlocked(s3);
        signalAndWait("clear-quota", "media-stopped");
        dispatchAndCheckBlocked(partial);
        Files.createFile(ROOT.resolve("partial-blocked"));

        UUID late = prepare(renamed);
        processingScheduler.dispatch();
        await().atMost(Duration.ofSeconds(25)).untilAsserted(() -> checkState(late, "RETRY_WAIT", 1));
        assertThat(ROOT.resolve("work/out/no-space")).isRegularFile();
        assertThat(ROOT.resolve("work/out/result.json")).doesNotExist();
        UUID next = prepare(healthy);
        processingScheduler.recover();
        processingScheduler.dispatch();
        checkState(next, "PENDING", 0);
        assertThat(ROOT.resolve("work/in/request.json")).isRegularFile();
        Files.createFile(ROOT.resolve("resume-after-space"));
        await().atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            processingScheduler.recover();
            processingScheduler.dispatch();
            checkState(next, "SUCCEEDED", 1);
        });
        checkAsset(next, 1);
        for (UUID blocked : new UUID[]{s3.jobId(), partial.jobId(), late}) {
            checkBlocked(blocked);
            assertThat(processingJobTransactions.claim(blocked)).isEmpty();
        }
    }

    /** Синхронизирует смену условий стенда с verify.py вне рабочей папки. */
    private void signalAndWait(String signal, String ready) throws IOException {
        Files.createFile(ROOT.resolve(signal));
        await().atMost(Duration.ofSeconds(30)).until(() -> Files.exists(ROOT.resolve(ready)));
    }

    /** Следующий запрос можно выдавать после уборки предыдущей попытки. */
    private void dispatchAndCheckBlocked(Fixture fixture) {
        UUID job = prepare(fixture);
        processingScheduler.dispatch();
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            checkBlocked(job);
            assertThat(ROOT.resolve("work/out/result.json")).doesNotExist();
        });
    }

    /** Проверяет зафиксированную причину и отсутствие автоматического повтора. */
    private void checkBlocked(UUID job) {
        assertThat(jdbc.queryForObject("""
            select state || '/' || last_error_code || '/' || attempt_count from video_processing_jobs
             where id=? and next_dispatch_at is null and next_attempt_at is null
            """, String.class, job)).isEqualTo("BLOCKED/NO_SPACE/1");
    }

    private UUID prepare(Fixture fixture) {
        UUID job = fixture.jobId();
        pendingJob(jdbc, job, fixture.source().submissionId());
        confirmParts(jdbc, job, fixture.source());
        return job;
    }

    private void recoverExisting(Fixture fixture, int interrupted) {
        UUID job = prepare(fixture);
        for (int attempt = 1; attempt <= interrupted; attempt++) {
            ProcessingClaim claim = processingJobTransactions.claim(job).orElseThrow();
            processingJobTransactions.fail(claim, ProcessingError.S3_UNAVAILABLE, true);
            due(job);
        }
        checkState(job, interrupted == 5 ? "RECONCILING" : "RETRY_WAIT", interrupted);
        processingScheduler.dispatch();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
            checkState(job, "SUCCEEDED", Math.min(5, interrupted + 1)));
        checkAsset(job, interrupted);
    }

    private void due(UUID job) {
        jdbc.update("update video_processing_jobs set next_dispatch_at=now(), next_attempt_at=now() where id=?", job);
    }

    private void checkState(UUID job, String state, int attempt) {
        assertThat(jdbc.queryForObject("""
            select state || '/' || attempt_count from video_processing_jobs where id=?
            """, String.class, job)).isEqualTo(state + "/" + attempt);
    }

    private void checkAsset(UUID job, int storedAttempt) {
        assertThat(jdbc.queryForObject("""
            select object_key from video_assets join video_processing_jobs using(submission_id)
             where video_processing_jobs.id=?
            """, String.class, job)).isEqualTo("v1/playback/" + job + "/" + storedAttempt + ".mp4");
    }

    private record Fixture(UUID jobId, ProcessingSource source) {
    }
}
