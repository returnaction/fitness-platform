package io.github.returnaction.fitness.videoproof.upload.storage;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Status;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier.Verification;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** HTTP-стенд проверяет реальные подписанные запросы. Не заменяет проверку прав в MinIO. */
class S3PartVerifierTest {
    private static final UUID ID = UUID.randomUUID();
    private static final String KEY = "v1/submissions/" + ID + "/init.mp4";
    private static final String VERSION = "<Version><Key>" + KEY + "</Key><VersionId>a+/b</VersionId></Version>";
    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(5);
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final byte[] bytes = new byte[65539];
    private HttpServer server;
    private byte[] hash;
    private String access;
    private String secret;
    private volatile String history = page(VERSION);
    private volatile String checksum;
    private volatile String encryption = "AES256";
    private volatile String headVersion = "a+/b";
    private volatile String getVersion = "a+/b";
    private volatile long headLength = bytes.length;
    private volatile boolean brokenStream;
    private volatile boolean unavailable;

    @BeforeEach
    void start(@TempDir Path temp) throws Exception {
        access = Files.writeString(temp.resolve("access"), "test-only").toString();
        secret = Files.writeString(temp.resolve("secret"), UUID.randomUUID().toString()).toString();
        bytes[bytes.length - 1] = 123;
        hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        checksum = Base64.getEncoder().encodeToString(hash);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/video-test/", this::respond);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void provesIntervalAndChecksVersionEvenWhenClientSentAnId() throws Exception {
        Verification result = check("a+/b", NOW, 100L);
        assertThat(result).isEqualTo(new Verification(Status.CONFIRMED, "video-test", KEY, "a+/b",
            NOW.minusSeconds(10).minusMillis(100), NOW.plusMillis(100)));
        assertThat(calls).containsExactly("LIST", "HEAD");
        assertThat(check("other", NOW, 100L).status()).isEqualTo(Status.CONFLICT);
    }

    @Test
    void streamsEntireExactVersionWhenOnlyEtagIsAvailable() throws Exception {
        checksum = null;
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.CONFIRMED);
        assertThat(calls).containsExactly("LIST", "HEAD", "GET");
        brokenStream = true;
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.VERIFYING);
        brokenStream = false;
        bytes[bytes.length - 1] = 0;
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.INTEGRITY_FAILURE);
    }

    @Test
    void malformedChecksumRequiresAStreamOfTheSameVersion() throws Exception {
        checksum = "???";
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.CONFIRMED);
        assertThat(calls).containsExactly("LIST", "HEAD", "GET");
        getVersion = "another";
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.VERIFYING);
    }

    @Test
    void wrongSizeOfAnUnambiguousVersionIsAnIntegrityFailure() throws Exception {
        headLength++;
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.INTEGRITY_FAILURE);
        assertThat(calls).containsExactly("LIST", "HEAD");
    }

    @Test
    void rejectsWrongChecksumAndDoesNotConfirmUnencryptedOrDifferentVersions() throws Exception {
        checksum = Base64.getEncoder().encodeToString(new byte[32]);
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.INTEGRITY_FAILURE);
        encryption = null;
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.VERIFYING);
        encryption = "AES256";
        headVersion = "wrong";
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.VERIFYING);
    }

    @Test
    void checksEveryPageAndNeverSelectsLatestOrSimilarKey() throws Exception {
        history = page(VERSION.replace(KEY, KEY + ".tmp"))
            .replace("<IsTruncated>false", "<NextKeyMarker>key</NextKeyMarker>"
                + "<NextVersionIdMarker>marker</NextVersionIdMarker><IsTruncated>true");
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.CONFIRMED);
        assertThat(calls).containsExactly("LIST", "LIST", "HEAD");
        history = history.replace(KEY + ".tmp", KEY);
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.VERIFYING);
    }

    @Test
    void ambiguityAndIncompleteEvidenceAreNeverMissing() throws Exception {
        for (String invalid : List.of(page(VERSION + VERSION), page(VERSION.replace("a+/b", "null")),
                page("<DeleteMarker><Key>" + KEY + "</Key></DeleteMarker>"),
                page("").replace("false", "true"), page("").replace(KEY, "different"),
                "<Error/>", "<!DOCTYPE foo>" + page(""), "<ListVersionsResult>")) {
            history = invalid;
            assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.VERIFYING);
        }
        unavailable = true;
        assertThat(check(null, DEADLINE.plusSeconds(1), 100L).status()).isEqualTo(Status.VERIFYING);
        assertThat(calls).containsOnly("LIST");
    }

    @Test
    void firstLateInspectionCannotTreatLastModifiedAsProofOfPutCompletion() throws Exception {
        history = page(VERSION.replace("</Version>",
            "<LastModified>" + DEADLINE.minusSeconds(2) + "</LastModified></Version>"));
        assertThat(check(null, DEADLINE.plusSeconds(120), 100L).status()).isEqualTo(Status.VERIFYING);
        assertThat(calls).containsExactly("LIST", "HEAD");
    }

    @Test
    void distinguishesProofBeforeDeadlineFromAmbiguousTimeAndProvenAbsence() throws Exception {
        assertThat(check(null, NOW, null).status()).isEqualTo(Status.VERIFYING);
        assertThat(check(null, DEADLINE.minusMillis(100), 100L).status()).isEqualTo(Status.VERIFYING);
        assertThat(check(null, DEADLINE.plusSeconds(1), 100L).status()).isEqualTo(Status.VERIFYING);
        history = page("");
        assertThat(check(null, NOW, 100L).status()).isEqualTo(Status.MISSING);
        assertThat(check(null, DEADLINE, 100L).status()).isEqualTo(Status.VERIFYING);
        assertThat(check(null, DEADLINE.plusMillis(100), 100L).status()).isEqualTo(Status.LATE);
    }

    private Verification check(String hint, Instant time, Long error) throws Exception {
        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        S3Properties properties = new S3Properties(endpoint, error, 2000, URI.create("https://phone.test"),
            "us-east-1", "video-test", true, 300, access, secret);
        S3PartVerifier verifier = new S3PartVerifier(new S3ReadClient(properties), properties,
            Clock.fixed(time, ZoneOffset.UTC));
        return verifier.verify(ID, -1, hint, bytes.length, hash, NOW.minusSeconds(10), DEADLINE);
    }

    private static String page(String content) {
        return "<ListVersionsResult><Name>video-test</Name><Prefix>" + KEY
            + "</Prefix><IsTruncated>false</IsTruncated>" + content + "</ListVersionsResult>";
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            URI uri = exchange.getRequestURI();
            if (auth == null || !auth.startsWith("AWS4-HMAC-SHA256 ") || uri.getRawQuery() == null
                || exchange.getRequestHeaders().getFirst("x-amz-content-sha256") == null) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            if (uri.getPath().equals("/video-test/") && uri.getQuery().contains("prefix=" + KEY)
                && uri.getQuery().contains("versions")) {
                calls.add("LIST");
                String body = uri.getQuery().contains("version-id-marker=marker") ? page(VERSION) : history;
                byte[] xml = body.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(unavailable ? 503 : 200, xml.length);
                exchange.getResponseBody().write(xml);
                return;
            }
            if (!uri.getPath().equals("/video-test/" + KEY) || !"versionId=a+/b".equals(uri.getQuery())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            calls.add(exchange.getRequestMethod());
            if ("HEAD".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("x-amz-version-id", headVersion);
                exchange.getResponseHeaders().set("Content-Length", String.valueOf(headLength));
                exchange.getResponseHeaders().set("ETag", "untrusted");
                exchange.getResponseHeaders().set("Last-Modified", "Tue, 15 Dec 2026 10:00:03 GMT");
                if (encryption != null) {
                    exchange.getResponseHeaders().set("x-amz-server-side-encryption", encryption);
                }
                if (checksum != null && "ENABLED".equals(exchange.getRequestHeaders().getFirst("x-amz-checksum-mode"))) {
                    exchange.getResponseHeaders().set("x-amz-checksum-sha256", checksum);
                }
                exchange.sendResponseHeaders(200, -1);
            } else {
                exchange.getResponseHeaders().set("x-amz-version-id", getVersion);
                int length = brokenStream ? bytes.length - 1 : bytes.length;
                exchange.sendResponseHeaders(200, length);
                exchange.getResponseBody().write(bytes, 0, length);
            }
        }
    }
}
