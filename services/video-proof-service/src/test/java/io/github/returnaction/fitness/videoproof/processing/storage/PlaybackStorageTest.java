package io.github.returnaction.fitness.videoproof.processing.storage;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.INTEGRITY_FAILED;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.NO_SPACE;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.S3_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.videoproof.playback.dto.PlaybackResponse;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackNotFoundException;
import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSource;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSource.Part;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

/** На HTTP-стенде проверяет байты, отказы и подписанные запросы. IAM проверяется отдельно на MinIO. */
class PlaybackStorageTest {
    private static final UUID JOB = UUID.randomUUID();
    private static final UUID SUBMISSION = UUID.randomUUID();
    private static final String PREFIX = "v1/playback/" + JOB + "/";
    private static final String FIRST = PREFIX + "1.mp4";
    private static final String SECOND = PREFIX + "2.mp4";
    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(5);
    private static final ProcessingClaim CLAIM = new ProcessingClaim(JOB, 1, DEADLINE);
    private static final URI ENDPOINT = URI.create("http://127.0.0.1:19000");
    private static final String VERSION = "a+/b";
    private static final byte[] VIDEO = new byte[123456];
    private final Map<String, String> history = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final CountDownLatch unblock = new CountDownLatch(1);
    private HttpServer server;
    private ProcessingProperties processing;
    private ProcessingS3Client client;
    private PlaybackStorage storage;
    private ProcessingSource source;
    private Path playback;
    private String sha256;
    private volatile Headers sent;
    private volatile byte[] uploaded;
    private volatile String responseVersion = VERSION;
    private volatile String changedHeader;
    private volatile int putStatus = 200;
    private volatile int listStatus = 200;
    private volatile int readStatus = 200;
    private volatile boolean broken;
    private volatile boolean stalled;
    private volatile boolean ambiguous;
    private volatile boolean corrupt;
    private volatile boolean dropPutResponse;

    @BeforeEach
    void start(@TempDir Path temp) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/video-test/", this::respond);
        server.start();
        String access = Files.writeString(temp.resolve("access"), "assembly-test").toString();
        String secret = Files.writeString(temp.resolve("secret"), UUID.randomUUID().toString()).toString();
        processing = new ProcessingProperties(temp.toString(), Duration.ofSeconds(5), Duration.ofSeconds(30),
            Duration.ofMinutes(15), access, secret);
        sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(VIDEO));
        String prefix = "v1/submissions/" + SUBMISSION + "/";
        source = new ProcessingSource(SUBMISSION, 1000, List.of(
            new Part(prefix + "init.mp4", VERSION, VIDEO.length, sha256),
            new Part(prefix + "parts/00000.m4s", VERSION, VIDEO.length, sha256)));
        playback = Files.write(temp.resolve("playback.mp4"), VIDEO);
        configure(ENDPOINT, true, "local");
    }

    private void configure(URI endpoint, boolean pathStyle, String... profiles) {
        if (client != null) {
            client.shutdown();
        }
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        S3Properties s3 = spy(new S3Properties(endpoint, 100L, 3000, URI.create("https://phone.test"),
            "us-east-1", "video-test", pathStyle, 900, "", ""));
        // После проверки конфигурации перенаправляем тестовые обращения на случайный порт.
        doReturn("http://127.0.0.1:" + server.getAddress().getPort() + "/video-test")
            .when(s3).bucketUrl(endpoint);
        client = new ProcessingS3Client(s3, new ProcessingCredentials(processing),
            Clock.fixed(NOW, ZoneOffset.UTC), environment);
        storage = new PlaybackStorage(client);
    }

    @AfterEach
    void stop() {
        unblock.countDown();
        client.shutdown();
        server.stop(0);
    }

    @Test
    void signsOnlyExactPlaybackGetAfterHeadWithoutCopyingVideo() {
        PlaybackAsset asset = new PlaybackAsset(SECOND, VERSION, VIDEO.length, sha256, 1000);
        PlaybackResponse response = storage.issueLink(SUBMISSION, asset, DEADLINE);
        assertThat(requests).containsExactly("HEAD " + SECOND);
        URI url = URI.create(response.url());
        assertThat(url.getHost()).isEqualTo("phone.test");
        assertThat(url.getPath()).isEqualTo("/video-test/" + SECOND);
        List<String> parameters = List.of(url.getQuery().split("&"));
        assertThat(parameters.containsAll(List.of("versionId=" + VERSION, "X-Amz-Expires=300",
            "X-Amz-SignedHeaders=host"))).isTrue();
        assertThat(parameters.stream().anyMatch(value -> value.startsWith("X-Amz-Signature="))).isTrue();
        assertThat(response.expiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThat(response.toString()).doesNotContain("phone.test", "X-Amz");
    }

    @Test
    void neverSignsMissingOrMismatchedObject() {
        PlaybackAsset asset = new PlaybackAsset(SECOND, VERSION, VIDEO.length, sha256, 1000);
        failure(() -> storage.issueLink(UUID.randomUUID(), asset, DEADLINE), INTEGRITY_FAILED, false);
        responseVersion = "latest";
        failure(() -> storage.issueLink(SUBMISSION, asset, DEADLINE), INTEGRITY_FAILED, false);
        readStatus = 404;
        assertThatThrownBy(() -> storage.issueLink(SUBMISSION, asset, DEADLINE))
            .isInstanceOf(PlaybackNotFoundException.class);
        readStatus = 503;
        failure(() -> storage.issueLink(SUBMISSION, asset, DEADLINE), S3_UNAVAILABLE, false);
        assertThat(requests).hasSize(4).containsOnly("HEAD " + SECOND);
    }

    @Test
    void downloadsOnlyTheAcceptedPlaybackVersionAndChecksItsBytes(@TempDir Path directory) throws IOException {
        PlaybackAsset asset = new PlaybackAsset(SECOND, VERSION, VIDEO.length, sha256, 1000);
        Path target = directory.resolve("input.mp4");
        storage.download(asset, target, DEADLINE);
        assertThat(Files.readAllBytes(target)).isEqualTo(VIDEO);
        assertThat(requests).containsExactly("GET " + SECOND);

        PlaybackAsset smaller = new PlaybackAsset(SECOND, VERSION, VIDEO.length - 1, sha256, 1000);
        failure(() -> storage.download(smaller, directory.resolve("size"), DEADLINE), INTEGRITY_FAILED, false);
        corrupt = true;
        failure(() -> storage.download(asset, directory.resolve("bad"), DEADLINE), INTEGRITY_FAILED, false);
        corrupt = false;
        responseVersion = "latest";
        failure(() -> storage.download(asset, directory.resolve("version"), DEADLINE), S3_UNAVAILABLE, false);
        assertThat(requests).hasSize(4).containsOnly("GET " + SECOND);
    }

    @Test
    void readsOnlyExactVersionsInOrder(@TempDir Path directory) throws Exception {
        Path target = directory.resolve("source.mp4");
        storage.download(source, target, DEADLINE);
        assertThat(Files.size(target)).isEqualTo(2L * VIDEO.length);
        assertThat(requests).containsExactly("GET " + source.parts().getFirst().objectKey(),
            "GET " + source.parts().getLast().objectKey());
    }

    @Test
    void doesNotTrustDifferentVersionOrShortStream(@TempDir Path directory) {
        responseVersion = "latest";
        failure(() -> storage.download(source, directory.resolve("wrong"), DEADLINE), S3_UNAVAILABLE, false);
        responseVersion = VERSION;
        broken = true;
        failure(() -> storage.download(source, directory.resolve("short"), DEADLINE), S3_UNAVAILABLE, false);
        broken = false;
        corrupt = true;
        failure(() -> storage.download(source, directory.resolve("bad"), DEADLINE), INTEGRITY_FAILED, false);
    }

    @Test
    void rejectsLargerThanConfirmedPartBeforeWritingBytes(@TempDir Path directory) throws IOException {
        Part part = source.parts().getFirst();
        ProcessingSource smaller = new ProcessingSource(SUBMISSION, 1000, List.of(
            new Part(part.objectKey(), VERSION, part.sizeBytes() - 1, sha256)));
        Path target = directory.resolve("source.mp4");
        failure(() -> storage.download(smaller, target, DEADLINE), INTEGRITY_FAILED, false);
        assertThat(Files.size(target)).isZero();
    }

    @Test
    void signsAndReadsBackTheCreatedVersion() {
        PlaybackAsset result = save();
        assertThat(result).isEqualTo(new PlaybackAsset(FIRST, VERSION, VIDEO.length, sha256, 1000));
        assertThat(requests).containsExactly("PUT " + FIRST, "GET " + FIRST);
        assertThat(sent.getFirst("If-None-Match")).isEqualTo("*");
        assertThat(sent.getFirst("Content-Type")).isEqualTo("video/mp4");
        assertThat(sent.getFirst("x-amz-meta-submission-id")).isEqualTo(SUBMISSION.toString());
        assertThat(sent.getFirst("x-amz-meta-duration-ms")).isEqualTo("1000");
        assertThat(sent.getFirst("x-amz-meta-size-bytes")).isEqualTo(Integer.toString(VIDEO.length));
        assertThat(sent.getFirst("x-amz-meta-sha256")).isEqualTo(sha256);
        assertThat(sent.getFirst("x-amz-checksum-sha256"))
            .isEqualTo(Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha256)));
        assertThat(sent.getFirst("Authorization")).contains("if-none-match", "x-amz-checksum-sha256");
        assertThat(uploaded).isEqualTo(VIDEO);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Content-Type", "x-amz-meta-submission-id", "x-amz-meta-duration-ms",
        "x-amz-meta-size-bytes", "x-amz-meta-sha256"})
    void rejectsWrongMetadata(String header) {
        changedHeader = header;
        failure(this::save, INTEGRITY_FAILED, false);
    }

    @Test
    void validatesDownloadedBytesAndSeparatesFailuresAfterPut() {
        corrupt = true;
        failure(this::save, INTEGRITY_FAILED, false);
        corrupt = false;
        readStatus = 403;
        failure(this::save, S3_UNAVAILABLE, true);
        responseVersion = "null";
        failure(this::save, S3_UNAVAILABLE, true);
        putStatus = 412;
        failure(this::save, S3_UNAVAILABLE, true);
        putStatus = 503;
        failure(this::save, S3_UNAVAILABLE, true);
        putStatus = 501;
        failure(this::save, NO_SPACE, false);
        putStatus = 507;
        failure(this::save, NO_SPACE, false);
    }

    @Test
    void reconcilesFifthPutAfterServerReadsBodyAndDropsConnection() {
        ProcessingClaim fifth = new ProcessingClaim(JOB, 5, DEADLINE);
        dropPutResponse = true;
        failure(() -> storage.save(fifth, source, playback, 1000, DEADLINE), S3_UNAVAILABLE, true);
        assertThat(uploaded).isEqualTo(VIDEO);
        String key = PREFIX + "5.mp4";
        assertThat(storage.recover(new ProcessingClaim(JOB, 5, null), source, DEADLINE))
            .contains(new PlaybackAsset(key, VERSION, VIDEO.length, sha256, 1000));
        assertThat(requests).containsExactly("PUT " + key, "LIST " + key, "GET " + key);
    }

    @Test
    void acceptsAudioTailOnRecoveryUpToTwoHundredMilliseconds() {
        history.put(FIRST, VERSION);
        ProcessingClaim retry = new ProcessingClaim(JOB, 2, DEADLINE);
        ProcessingSource shorter = new ProcessingSource(SUBMISSION, 800, source.parts());
        assertThat(storage.recover(retry, shorter, DEADLINE)).isPresent();
        ProcessingSource tooShort = new ProcessingSource(SUBMISSION, 799, source.parts());
        failure(() -> storage.recover(retry, tooShort, DEADLINE), INTEGRITY_FAILED, false);
    }

    @Test
    void selectsLatestValidVersionWithoutPutOnRetryAndFinalReconciliation() {
        history.put(FIRST, VERSION);
        history.put(SECOND, VERSION);
        ProcessingClaim retry = new ProcessingClaim(JOB, 3, DEADLINE);
        ProcessingClaim last = new ProcessingClaim(JOB, 5, null);
        PlaybackAsset expected = new PlaybackAsset(SECOND, VERSION, VIDEO.length, sha256, 1000);
        assertThat(storage.recover(retry, source, DEADLINE)).contains(expected);
        assertThat(requests).containsExactly("LIST " + SECOND, "GET " + SECOND);
        requests.clear();
        assertThat(storage.recover(last, source, DEADLINE)).contains(expected);
        assertThat(requests).containsExactly("LIST " + PREFIX + "5.mp4", "LIST " + PREFIX + "4.mp4",
            "LIST " + PREFIX + "3.mp4", "LIST " + SECOND, "GET " + SECOND);
    }

    @Test
    void doesNotAcceptAmbiguousVersionsOrTreatDeniedListingAsAbsence() {
        ProcessingClaim retry = new ProcessingClaim(JOB, 3, DEADLINE);
        assertThat(storage.recover(retry, source, DEADLINE)).isEmpty();
        history.put(SECOND, VERSION);
        ambiguous = true;
        failure(() -> storage.recover(retry, source, DEADLINE), INTEGRITY_FAILED, false);
        history.put(FIRST, VERSION);
        assertThat(storage.recover(retry, source, DEADLINE)).get().extracting(PlaybackAsset::objectKey).isEqualTo(FIRST);
        listStatus = 403;
        failure(() -> storage.recover(retry, source, DEADLINE), S3_UNAVAILABLE, true);
    }

    @Test
    @Timeout(5)
    void boundsFullResponseIncludingStalledBody(@TempDir Path directory) {
        stalled = true;
        failure(() -> storage.download(source, directory.resolve("source.mp4"), NOW.plusSeconds(1)),
            S3_UNAVAILABLE, false);
        assertThat(requests).hasSize(1);
    }

    @Test
    void doesNotUploadAfterDeadline() {
        failure(() -> storage.save(CLAIM, source, playback, 1000, NOW), TIMEOUT, false);
        assertThat(requests).isEmpty();
    }

    @Test
    void refusesHttpOutsideSingleLocalOrTestProfileAndExactPathStyleEndpoint() {
        configure(ENDPOINT, true, "production");
        failure(this::save, S3_UNAVAILABLE, false);
        configure(ENDPOINT, true, "local", "production");
        failure(this::save, S3_UNAVAILABLE, false);
        configure(ENDPOINT, false, "local");
        failure(this::save, S3_UNAVAILABLE, false);
        configure(URI.create("http://127.0.0.1:19001"), true, "local");
        failure(this::save, S3_UNAVAILABLE, false);
        configure(URI.create("http://localhost:19000"), true, "local");
        failure(this::save, S3_UNAVAILABLE, false);
        assertThat(requests).isEmpty();
        configure(URI.create("https://storage.test"), true, "production");
        assertThat(save().objectVersion()).isEqualTo(VERSION);
    }

    private PlaybackAsset save() {
        return storage.save(CLAIM, source, playback, 1000, DEADLINE);
    }

    private static void failure(Runnable action, ProcessingError expected, boolean uncertain) {
        ProcessingFailure failure = catchThrowableOfType(ProcessingFailure.class, action::run);
        assertThat(failure).isNotNull();
        assertThat(failure.error()).isEqualTo(expected);
        assertThat(failure.uncertain()).isEqualTo(uncertain);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String authorization = exchange.getRequestHeaders().getFirst("Authorization");
            URI uri = exchange.getRequestURI();
            if (authorization == null || !authorization.startsWith("AWS4-HMAC-SHA256 Credential=assembly-test/")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            String key = uri.getPath().substring("/video-test/".length());
            if (key.isEmpty()) {
                list(exchange, uri);
            } else if ("PUT".equals(exchange.getRequestMethod())) {
                requests.add("PUT " + key);
                sent = exchange.getRequestHeaders();
                uploaded = exchange.getRequestBody().readAllBytes();
                if (dropPutResponse) {
                    history.put(key, VERSION);
                    return;
                }
                exchange.getResponseHeaders().set("x-amz-version-id", responseVersion);
                String error = putStatus == 501 ? "<Error><Code>XMinioStorageFull</Code></Error>" : "";
                reply(exchange, putStatus, error);
            } else if ("versionId=a+/b".equals(uri.getQuery())) {
                requests.add(exchange.getRequestMethod() + " " + key);
                read(exchange);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
        }
    }

    private void list(HttpExchange exchange, URI uri) throws IOException {
        String key = List.of(uri.getQuery().split("&")).stream().filter(field -> field.startsWith("prefix="))
            .findFirst().orElseThrow().substring("prefix=".length());
        requests.add("LIST " + key);
        String item = history.containsKey(key)
            ? "<Version><Key>" + key + "</Key><VersionId>" + history.get(key) + "</VersionId></Version>" : "";
        reply(exchange, listStatus, "<ListVersionsResult><Name>video-test</Name><Prefix>" + key
            + "</Prefix><IsTruncated>false</IsTruncated>" + item + (ambiguous && key.equals(SECOND) ? item : "")
            + "</ListVersionsResult>");
    }

    private void read(HttpExchange exchange) throws IOException {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "video/mp4");
        headers.set("x-amz-version-id", responseVersion);
        headers.set("x-amz-server-side-encryption", "AES256");
        headers.set("x-amz-meta-submission-id", SUBMISSION.toString());
        headers.set("x-amz-meta-duration-ms", "1000");
        headers.set("x-amz-meta-size-bytes", Integer.toString(VIDEO.length));
        headers.set("x-amz-meta-sha256", sha256);
        if (changedHeader != null) {
            headers.set(changedHeader, "invalid");
        }
        if (exchange.getRequestMethod().equals("HEAD")) {
            headers.set("Content-Length", Integer.toString(VIDEO.length));
            exchange.sendResponseHeaders(readStatus, -1);
            return;
        }
        exchange.sendResponseHeaders(readStatus, VIDEO.length);
        if (stalled) {
            try {
                unblock.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (corrupt) {
            exchange.getResponseBody().write(new byte[]{1});
            exchange.getResponseBody().write(VIDEO, 1, VIDEO.length - 1);
        } else {
            exchange.getResponseBody().write(VIDEO, 0, broken ? VIDEO.length - 1 : VIDEO.length);
        }
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
