package io.github.returnaction.fitness.videoproof.processing.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Файлы настоящие, управляем только часами и публикацией ответа скрипта. */
class ProcessingWorkspaceTest {
    @TempDir
    Path root;
    private final UUID jobId = UUID.randomUUID();
    private final List<ProcessingClaim> noSpace = new ArrayList<>();
    private ProcessingWorkspace workspace;
    private ProcessingProperties properties;
    private Path request;
    private Path result;

    @BeforeEach
    void prepare() throws IOException {
        request = Files.createDirectory(root.resolve("in")).resolve("request.json");
        result = Files.createDirectory(root.resolve("out")).resolve("result.json");
        properties = new ProcessingProperties(root.toString(), Duration.ofSeconds(5), Duration.ofSeconds(30),
            Duration.ofMinutes(15), "access", "secret");
        workspace = new ProcessingWorkspace(properties, Clock.systemUTC());
        Files.writeString(workspace.source(), "closed");
    }

    @Test
    void publishesOnlyOwnerAndDeadlineAndAwaitsMatchingReply() throws Exception {
        ProcessingClaim claim = new ProcessingClaim(jobId, 2, Instant.now().plusSeconds(10));
        CompletableFuture<Long> duration = CompletableFuture.supplyAsync(() -> workspace.assemble(claim));
        await().until(() -> Files.exists(request));
        JsonNode node = JsonMapper.shared().readTree(Files.readString(request));
        assertThat(node.size()).isEqualTo(3);
        assertThat(node.get("jobId").asString()).isEqualTo(jobId.toString());
        assertThat(node.get("attemptCount").intValue()).isEqualTo(2);
        assertThat(Instant.parse(node.get("deadlineAt").asString())).isEqualTo(claim.leaseUntil());
        assertThat(root.resolve("in/request.tmp")).doesNotExist();
        assertThat(workspace.source()).hasContent("closed");
        Files.writeString(workspace.playback(), "complete");
        respond(UUID.randomUUID(), 2, "\"durationMs\":500");
        await().during(Duration.ofMillis(250)).until(() -> !duration.isDone());
        respond(jobId, 2, "\"durationMs\":1500");
        assertThat(duration.get(5, TimeUnit.SECONDS)).isEqualTo(1500);
        assertThat(workspace.clean(noSpace::add)).isTrue();
        assertThat(noSpace).isEmpty();
        assertEmpty();
    }

    @Test
    void keepsPartialFilesAndRejectsLateSuccessUntilMatchingStop() throws IOException {
        ProcessingClaim claim = expireDuringWait();
        assertThat(workspace.clean(noSpace::add)).isFalse();
        respond(jobId, 1, "\"errorCode\":\"NO_SPACE\"");
        assertThat(workspace.clean(noSpace::add)).isFalse();
        assertThat(noSpace).isEmpty();
        assertThat(request).exists();
        assertThat(workspace.source()).exists();
        assertThat(root.resolve("out/playback.part.mp4")).exists();
        respond(claim.jobId(), claim.attemptCount(), "\"durationMs\":1500");
        assertThat(new ProcessingWorkspace(properties, Clock.systemUTC()).clean(noSpace::add)).isTrue();
        assertThat(noSpace).isEmpty();
        assertEmpty();
    }

    @Test
    void recordsLateNoSpaceBeforeRemovingRequestAndSurvivesFailedCommit() throws IOException {
        ProcessingClaim claim = expireDuringWait();
        respond(jobId, 2, "\"errorCode\":\"NO_SPACE\"");
        assertThatThrownBy(() -> workspace.clean(owner -> {
            assertThat(request).exists();
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(request).exists();
        assertThat(result).exists();
        assertThat(new ProcessingWorkspace(properties, Clock.systemUTC()).clean(noSpace::add)).isTrue();
        assertThat(noSpace).containsExactly(claim);
        assertEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"durationMs\":0", "\"durationMs\":1.5", "\"durationMs\":\"1\"",
        "\"durationMs\":1,\"errorCode\":\"NO_SPACE\"", "\"durationMs\":1,\"durationMs\":2",
        "\"errorCode\":\"SUCCEEDED\"", "\"durationMs\":9223372036854775808"})
    void malformedAnswerCannotReleaseTheWorkspace(String fields) throws IOException {
        expireDuringWait();
        respond(jobId, 2, fields);
        assertThat(workspace.clean(noSpace::add)).isFalse();
        assertThat(noSpace).isEmpty();
        assertThat(request).exists();
        assertThat(workspace.source()).exists();
    }

    @Test
    void ignoresOversizedOrNonRegularReplyUntilDeadline() throws IOException {
        Files.createDirectory(result);
        expireDuringWait();
        assertThat(workspace.clean(noSpace::add)).isFalse();
        Files.delete(result);
        Files.writeString(result, " ".repeat(1025));
        assertThat(workspace.clean(noSpace::add)).isFalse();
        assertThat(request).exists();
    }

    @Test
    void cleansOrphansWhenThereIsNoRequestAndLeavesDirectories() throws IOException {
        Files.writeString(root.resolve("in/request.tmp"), "incomplete");
        Files.writeString(workspace.playback(), "old");
        Files.writeString(root.resolve("out/result.tmp"), "incomplete");
        Files.createFile(root.resolve("out/no-space"));
        respond(jobId, 1, "\"errorCode\":\"NO_SPACE\"");
        assertThat(workspace.clean(noSpace::add)).isTrue();
        assertThat(noSpace).isEmpty();
        assertEmpty();
    }

    private ProcessingClaim expireDuringWait() throws IOException {
        Instant now = Instant.now();
        ProcessingClaim claim = new ProcessingClaim(jobId, 2, now.plusSeconds(1));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(now, claim.leaseUntil().minusMillis(1), claim.leaseUntil());
        ProcessingWorkspace waiting = new ProcessingWorkspace(properties, clock);
        Files.writeString(root.resolve("out/playback.part.mp4"), "partial");
        assertThatThrownBy(() -> waiting.assemble(claim)).isInstanceOfSatisfying(ProcessingFailure.class, error -> {
            assertThat(error.error()).isEqualTo(ProcessingError.TIMEOUT);
            assertThat(error.uncertain()).isTrue();
        });
        return claim;
    }

    private void respond(UUID job, int attempt, String fields) throws IOException {
        Path pending = root.resolve("out/result.tmp");
        Files.writeString(pending, "{\"jobId\":\"" + job + "\",\"attemptCount\":" + attempt + "," + fields + "}");
        Files.move(pending, result, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private void assertEmpty() {
        assertThat(root.resolve("in")).isEmptyDirectory();
        assertThat(root.resolve("out")).isEmptyDirectory();
    }
}
