package io.github.returnaction.fitness.videoproof.upload.storage;

import static software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING;

import io.github.returnaction.fitness.videoproof.capture.exception.CaptureException;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;

/** Локальная подпись SigV4. Ключи читаются при запуске, до блокировок PostgreSQL. */
@Component
public final class S3UploadSigner {
    private final AwsV4HttpSigner signer = AwsV4HttpSigner.create();
    private final AwsCredentialsIdentity credentials;
    private final S3Properties properties;
    private final String baseUrl;

    public S3UploadSigner(S3Properties properties) throws IOException {
        this.properties = properties;
        this.baseUrl = properties.bucketUrl(properties.presignEndpoint());
        this.credentials = loadCredentials(properties);
    }

    static AwsCredentialsIdentity loadCredentials(S3Properties properties) throws IOException {
        if (properties.accessKeyFile().isBlank() && properties.secretKeyFile().isBlank()) {
            return null;
        }
        String access = Files.readString(Path.of(properties.accessKeyFile())).strip();
        String secret = Files.readString(Path.of(properties.secretKeyFile())).strip();
        return AwsCredentialsIdentity.create(access, secret);
    }

    /** Один путь для выдачи ссылки, поиска истории и проверки версии. */
    public static String objectKey(UUID submissionId, int partNumber) {
        String suffix = partNumber == -1 ? "init.mp4" : String.format(Locale.ROOT, "parts/%05d.m4s", partNumber);
        return "v1/submissions/" + submissionId + "/" + suffix;
    }

    /** SigV4 задаёт начало и длительность целыми секундами. Не округляем срок вверх. */
    public SignedUpload sign(UUID submissionId, int partNumber, long sizeBytes, byte[] sha256,
                             Instant now, Instant deadline) {
        Instant start = now.truncatedTo(ChronoUnit.SECONDS);
        long seconds = Math.min(properties.presignTtlSeconds(), ChronoUnit.SECONDS.between(start, deadline));
        if (credentials == null || seconds < 1) {
            throw new CaptureException("service_unavailable");
        }

        boolean init = partNumber == -1;
        String url = baseUrl + "/" + objectKey(submissionId, partNumber);
        Map<String, String> headers = Map.of(
            "Content-Type", init ? "video/mp4" : "video/iso.segment",
            "Content-Length", Long.toString(sizeBytes),
            "If-None-Match", "*",
            "x-amz-checksum-sha256", Base64.getEncoder().encodeToString(sha256)
        );
        SdkHttpRequest.Builder put = SdkHttpRequest.builder().method(SdkHttpMethod.PUT).uri(url);
        headers.forEach(put::putHeader);
        SdkHttpRequest signed = signer.sign(request -> request.identity(credentials)
            .request(put.build())
            .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "s3")
            .putProperty(AwsV4HttpSigner.REGION_NAME, properties.region())
            .putProperty(AwsV4HttpSigner.AUTH_LOCATION, QUERY_STRING)
            .putProperty(AwsV4HttpSigner.SIGNING_CLOCK, Clock.fixed(start, ZoneOffset.UTC))
            .putProperty(AwsV4HttpSigner.EXPIRATION_DURATION, Duration.ofSeconds(seconds))
            .putProperty(AwsV4HttpSigner.PAYLOAD_SIGNING_ENABLED, false)
            .putProperty(AwsV4HttpSigner.DOUBLE_URL_ENCODE, false)
            .putProperty(AwsV4HttpSigner.NORMALIZE_PATH, false)
        ).request();
        return new SignedUpload(partNumber, signed.getUri().toString(), start.plusSeconds(seconds), headers);
    }
}
