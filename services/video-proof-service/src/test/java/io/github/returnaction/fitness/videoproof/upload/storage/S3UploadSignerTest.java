package io.github.returnaction.fitness.videoproof.upload.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class S3UploadSignerTest {
    private static final UUID ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-13T16:05:01.750Z");

    @TempDir
    Path directory;

    @Test
    void signsAllPutConditionsForFiveObjectsWithoutExposingUrlInToString() throws IOException {
        S3UploadSigner signer = signer(true, 300);
        byte[] hash = new byte[32];
        hash[0] = (byte) 255;
        for (int part = -1; part < 4; part++) {
            SignedUpload upload = signer.sign(ID, part, 123, hash, NOW, NOW.plusSeconds(600));
            String path = part == -1 ? "init.mp4" : "parts/0000" + part + ".m4s";
            URI uri = URI.create(upload.url());
            assertThat(uri.getPath()).isEqualTo("/private-video/v1/submissions/" + ID + "/" + path);
            assertThat(uri.getQuery()).contains("X-Amz-Date=20261213T160501Z", "X-Amz-Expires=300",
                "X-Amz-SignedHeaders=content-length;content-type;host;if-none-match;x-amz-checksum-sha256");
            assertThat(upload.requiredHeaders()).isEqualTo(Map.of(
                "Content-Type", part == -1 ? "video/mp4" : "video/iso.segment",
                "Content-Length", "123", "If-None-Match", "*",
                "x-amz-checksum-sha256", Base64.getEncoder().encodeToString(hash)));
            assertThat(upload.expiresAt()).isEqualTo(Instant.parse("2026-12-13T16:10:01Z"));
            assertThat(upload.toString()).doesNotContain("http", "X-Amz", "checksum");
        }
    }

    @Test
    void capsTtlAtDeadlineAndSupportsVirtualHost() throws IOException {
        S3UploadSigner signer = signer(false, 90);
        SignedUpload part = signer.sign(ID, 314, 234, new byte[32], NOW, NOW.plusSeconds(40));
        URI uri = URI.create(part.url());
        assertThat(uri.getHost()).isEqualTo("private-video.minio.test");
        assertThat(uri.getPath()).endsWith("/parts/00314.m4s");
        assertThat(uri.getQuery()).contains("X-Amz-Expires=40");
        assertThat(part.expiresAt()).isEqualTo(Instant.parse("2026-12-13T16:05:41Z"));
        assertThat(signer.sign(ID, 3, 234, new byte[32], NOW, NOW.plusSeconds(120)).expiresAt())
            .isEqualTo(Instant.parse("2026-12-13T16:06:31Z"));
        assertThatThrownBy(() -> signer.sign(ID, 3, 234, new byte[32], NOW, NOW.plusMillis(100)))
            .isInstanceOf(CaptureException.class).hasMessage("service_unavailable");
    }

    @Test
    void neverFallsBackToDefaultCredentials() throws IOException {
        S3UploadSigner signer = new S3UploadSigner(new S3Properties(URI.create("https://internal.test"),
            100L, 3000, URI.create("https://minio.test"), "us-east-1",
            "private-video", true, 300, "", ""));
        assertThatThrownBy(() -> signer.sign(ID, 0, 123, new byte[32], NOW, NOW.plusSeconds(300)))
            .isInstanceOf(CaptureException.class).hasMessage("service_unavailable");
    }

    private S3UploadSigner signer(boolean pathStyle, int ttl) throws IOException {
        Path access = Files.writeString(directory.resolve("access"), "test-only");
        Path secret = Files.writeString(directory.resolve("secret"), UUID.randomUUID().toString());
        return new S3UploadSigner(new S3Properties(URI.create("https://internal.test"),
            100L, 3000, URI.create("https://minio.test"), "us-east-1",
            "private-video", pathStyle, ttl, access.toString(), secret.toString()));
    }
}
