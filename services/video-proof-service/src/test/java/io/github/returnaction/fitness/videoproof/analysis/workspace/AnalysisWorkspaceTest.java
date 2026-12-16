package io.github.returnaction.fitness.videoproof.analysis.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import io.github.returnaction.fitness.videoproof.processing.storage.PlaybackStorage;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Моделирует публикации worker в настоящих каталогах и управляет временем без ожидания 15 минут. */
class AnalysisWorkspaceTest {
    private static final PlaybackAsset FIRST = new PlaybackAsset("first", "v1", 10, "hash1", 1000);
    private static final PlaybackAsset SECOND = new PlaybackAsset("second", "v2", 20, "hash2", 2000);
    private static final Instant START = Instant.parse("2026-12-16T10:00:00Z");
    private final PlaybackStorage storage = mock(PlaybackStorage.class);
    private final Clock clock = mock(Clock.class);
    private final AtomicReference<Instant> now = new AtomicReference<>(START);
    private final AtomicInteger activePolls = new AtomicInteger();
    @TempDir
    Path root;
    private Path request;
    private Path video;
    private Path result;
    private Path running;
    private ProcessingProperties properties;
    private AnalysisWorkspace workspace;

    @BeforeEach
    void prepare() throws IOException {
        request = Files.createDirectories(root.resolve("ai/in")).resolve("request.json");
        video = request.resolveSibling("input.mp4");
        result = Files.createDirectories(root.resolve("ai/out")).resolve("result.json");
        running = result.resolveSibling("running");
        properties = new ProcessingProperties(root.toString(), Duration.ofSeconds(5), Duration.ofSeconds(30),
            Duration.ofMinutes(15), "access", "secret");
        when(clock.instant()).thenAnswer(invocation -> {
            if (Files.exists(running)) {
                activePolls.incrementAndGet();
            }
            return now.get();
        });
        doAnswer(invocation -> {
            PlaybackAsset asset = invocation.getArgument(0);
            Files.writeString(video, asset.objectVersion());
            return null;
        }).when(storage).download(any(PlaybackAsset.class), eq(video), any(Instant.class));
        workspace = new AnalysisWorkspace(properties, storage, clock);
    }

    @Test
    void busyCallRetriesAfterFirstVideoAndIgnoresItsLateResult() throws Exception {
        Path ffmpeg = Files.createDirectory(root.resolve("in")).resolve("request.json");
        Files.writeString(ffmpeg, "assembly");
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        String firstId = claim();
        assertBusy();
        workspace.recover();
        verify(storage).download(eq(FIRST), eq(video), any(Instant.class));
        verifyNoMoreInteractions(storage);
        assertThat(video).hasContent("v1");
        assertThat(request).exists();
        finish(firstId, "[12,10,14]");
        assertThat(first.get(5, TimeUnit.SECONDS).getOk().getCandidateCountsList()).containsExactly(12, 10, 14);
        assertClean();

        now.set(START.plusSeconds(1800));
        CompletableFuture<CountPushUpsResponse> second = submit(SECOND);
        String secondId = claim();
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(video).hasContent("v2");
        publish(ok(firstId, "[12,10,14]"));
        await().during(Duration.ofMillis(250)).until(() -> !second.isDone());
        finish(secondId, "[0,0,1]");
        CountPushUpsResponse answer = second.get(5, TimeUnit.SECONDS);
        assertThat(answer.getOk().getCounterVersion()).isEqualTo("experiment-2");
        assertThat(answer.getOk().getCandidateCountsList()).containsExactly(0, 0, 1);
        assertThat(ffmpeg).hasContent("assembly");
        assertClean();
    }

    @Test
    void cancelsAtLimitButDoesNotOverwriteVideoUntilWorkerStops() throws Exception {
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        String id = claim();
        await().until(() -> activePolls.get() >= 3);
        now.set(START.plusSeconds(899));
        await().during(Duration.ofMillis(250)).until(() -> !first.isDone());
        now.set(START.plusSeconds(900));
        assertFailure(first, Status.Code.ABORTED);
        assertThat(request).doesNotExist();
        assertThat(video).hasContent("v1");
        assertBusy();
        finish(id, "[42,42,42]");
        new AnalysisWorkspace(properties, storage, clock).recover();
        assertClean();
    }

    @Test
    void stopsWaitingIfWorkerExitedWithoutPublishing() throws Exception {
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        claim();
        await().until(() -> activePolls.get() >= 3);
        Files.delete(running);
        assertFailure(first, Status.Code.UNAVAILABLE);
        assertClean();
    }

    @Test
    void missingWorkerRequiresRetry() throws Exception {
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        await().until(() -> Files.exists(request));
        now.set(START.plusSeconds(5));
        assertFailure(first, Status.Code.UNAVAILABLE);
        assertClean();
    }

    @Test
    void deletesPartialDownloadAndDoesNotPublishRequestOnStorageFailure() {
        doAnswer(invocation -> {
            Files.writeString(video, "partial");
            throw new ProcessingFailure(ProcessingError.INTEGRITY_FAILED);
        }).when(storage).download(eq(FIRST), eq(video), any(Instant.class));
        assertFailure(submit(FIRST), Status.Code.UNAVAILABLE);
        assertClean();
    }

    @ParameterizedTest
    @ValueSource(strings = {"[0,1]", "[-1,0,0]", "[1,2.0,3]", "[1,2,2147483648]", "[1,2,\"3\"]"})
    void rejectsMalformedEstimate(String counts) throws Exception {
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        finish(claim(), counts);
        assertFailure(first, Status.Code.UNAVAILABLE);
        assertClean();
    }

    @Test
    void fastWorkerMayFinishBetweenPollsWithoutRecognizingMovement() throws Exception {
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        String id = claim();
        publish("{\"requestId\":\"" + id + "\",\"status\":\"NOT_RECOGNIZED\",\"version\":\"v1\"}");
        Files.delete(running);
        assertThat(first.get(5, TimeUnit.SECONDS).getNotRecognizedVersion()).isEqualTo("v1");
        assertClean();
    }

    @Test
    void workerClaimedBeforeFiveSecondsButNextPollIsAfterDeadline() throws Exception {
        // Публикуем running между двумя проверками. Первый опрос после захвата строго в 5,010 с.
        AtomicReference<String> claimed = new AtomicReference<>();
        doAnswer(invocation -> {
            if (Files.exists(request) && claimed.get() == null) {
                JsonNode body = JsonMapper.shared().readTree(Files.readString(request));
                assertThat(body.get("startBeforeMs").longValue()).isEqualTo(START.plusSeconds(5).toEpochMilli());
                now.set(START.plusMillis(4950));
                claimed.set(body.get("requestId").asString());
                Files.writeString(running, claimed.get());
                now.set(START.plusMillis(5010));
            }
            if (Files.exists(running)) {
                activePolls.incrementAndGet();
            }
            return now.get();
        }).when(clock).instant();
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        await().until(() -> activePolls.get() >= 3 || first.isDone());
        assertThat(request).exists();
        String id = claimed.get();
        now.set(START.plusSeconds(6));
        finish(id, "[15,16,17]");
        assertThat(first.get(5, TimeUnit.SECONDS).getOk().getCandidateCounts(0)).isEqualTo(15);
        assertClean();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ERROR", "TIMEOUT", "NO_ESTIMATE", "NOT_RECOGNIZED"})
    void technicalOrIncompleteReplyNeverOpensCard(String status) throws Exception {
        CompletableFuture<CountPushUpsResponse> first = submit(FIRST);
        String id = claim();
        publish("{\"requestId\":\"" + id + "\",\"status\":\"" + status + "\"}");
        Files.delete(running);
        assertFailure(first, "TIMEOUT".equals(status) ? Status.Code.ABORTED : Status.Code.UNAVAILABLE);
        assertClean();
    }

    private static void assertFailure(CompletableFuture<CountPushUpsResponse> call, Status.Code code) {
        ExecutionException failure = catchThrowableOfType(ExecutionException.class,
            () -> call.get(5, TimeUnit.SECONDS));
        assertThat(failure).isNotNull();
        assertThat(Status.fromThrowable(failure.getCause()).getCode()).isEqualTo(code);
    }

    @Test
    void recoveryStartsImmediatelyAndRepeatsWithConfiguredDelay() {
        new ApplicationContextRunner().withUserConfiguration(Scheduling.class)
            .withPropertyValues("video-proof.processing.recovery-delay=30s")
            .withBean(TaskScheduler.class, () -> mock(TaskScheduler.class))
            .withBean(AnalysisWorkspace.class, () -> workspace)
            .run(started -> {
                String method = AnalysisWorkspace.class.getName() + ".recover";
                assertThat(started.getBean(ScheduledTaskHolder.class).getScheduledTasks())
                    .filteredOn(task -> method.equals(task.toString())).singleElement().satisfies(scheduled -> {
                        FixedDelayTask task = (FixedDelayTask) scheduled.getTask();
                        assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ZERO);
                        assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofSeconds(30));
                    });
            });
        verifyNoInteractions(storage);
    }

    @EnableScheduling
    static class Scheduling {}

    private CompletableFuture<CountPushUpsResponse> submit(PlaybackAsset asset) {
        return CompletableFuture.supplyAsync(() -> workspace.count(asset));
    }

    private void assertBusy() {
        StatusRuntimeException failure = catchThrowableOfType(StatusRuntimeException.class,
            () -> new AnalysisWorkspace(properties, storage, clock).count(SECOND));
        assertThat(failure).isNotNull();
        assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.RESOURCE_EXHAUSTED);
    }

    private String claim() throws IOException {
        await().until(() -> Files.exists(request));
        JsonNode node = JsonMapper.shared().readTree(Files.readString(request));
        assertThat(node.get("startBeforeMs").longValue())
            .isBetween(clock.instant().toEpochMilli(), clock.instant().plusSeconds(5).toEpochMilli());
        String id = UUID.fromString(node.get("requestId").asString()).toString();
        Files.writeString(running.resolveSibling("running.tmp"), id);
        Files.move(running.resolveSibling("running.tmp"), running, StandardCopyOption.ATOMIC_MOVE);
        assertThat(JsonMapper.shared().readTree(Files.readString(request))).isEqualTo(node);
        return id;
    }

    private void finish(String id, String counts) throws IOException {
        publish(ok(id, counts));
        Files.delete(running);
    }

    private static String ok(String id, String counts) {
        return "{\"requestId\":\"" + id + "\",\"status\":\"OK\",\"version\":\"experiment-2\",\"counts\":" + counts + "}";
    }

    private void publish(String json) throws IOException {
        Path temp = Files.writeString(result.resolveSibling("result.tmp"), json);
        Files.move(temp, result, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private void assertClean() {
        assertThat(video.getParent()).isEmptyDirectory();
        assertThat(result.getParent()).isEmptyDirectory();
    }
}
