package io.github.returnaction.fitness.videoproof.upload.storage;

import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import io.github.returnaction.fitness.videoproof.upload.service.PartVerifier;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.SdkHttpMethod;

/** Проверка исходных байтов до записи video_parts. Время MinIO Last-Modified не доказывает срок. */
@Component
@RequiredArgsConstructor
final class S3PartVerifier implements PartVerifier {
    private static final Set<String> ENCRYPTION = Set.of("AES256", "aws:kms", "aws:kms:dsse");
    private final S3ReadClient client;
    private final S3Properties properties;
    private final Clock clock;

    @Override
    public Verification verify(UUID submissionId, int partNumber, String versionHint, long sizeBytes,
                               byte[] sha256, Instant uploadStartedAt, Instant uploadDeadlineAt) {
        String key = S3UploadSigner.objectKey(submissionId, partNumber);
        Instant started = clock.instant();
        Long error = properties.clockErrorMillis();
        try {
            String version = S3VersionHistory.uniqueVersion(client, properties.bucket(), key);
            if (version == null) {
                // Проверка, начавшаяся до срока, не доказывает отсутствие после него.
                if (error != null && !started.minusMillis(error).isBefore(uploadDeadlineAt)) {
                    return new Verification(Status.LATE);
                }
                return new Verification(clock.instant().isBefore(uploadDeadlineAt) ? Status.MISSING : Status.VERIFYING);
            }
            if (versionHint != null && !version.equals(versionHint)) {
                return new Verification(Status.CONFLICT);
            }
            Status status = inspect(key, version, sizeBytes, sha256);
            if (status != Status.CONFIRMED) {
                return new Verification(status);
            }
            Instant completed = clock.instant();
            if (error == null || started.isBefore(uploadStartedAt) || completed.isBefore(started)
                || !completed.plusMillis(error).isBefore(uploadDeadlineAt)) {
                return new Verification(Status.VERIFYING);
            }
            return new Verification(Status.CONFIRMED, properties.bucket(), key, version,
                uploadStartedAt.minusMillis(error), completed.plusMillis(error));
        } catch (IOException | IllegalArgumentException errorReadingVersion) {
            // Отказ провайдера и повреждённые метаданные не доказывают потерю файла.
            return new Verification(Status.VERIFYING);
        }
    }

    private Status inspect(String key, String version, long sizeBytes, byte[] expected) throws IOException {
        HttpURLConnection head = client.version(key, version, SdkHttpMethod.HEAD);
        try {
            String encryption = head.getHeaderField("x-amz-server-side-encryption");
            if (!version.equals(head.getHeaderField("x-amz-version-id"))
                || encryption == null || !ENCRYPTION.contains(encryption) || head.getContentLengthLong() < 0) {
                return Status.VERIFYING;
            }
            if (head.getContentLengthLong() != sizeBytes) {
                return Status.INTEGRITY_FAILURE;
            }
            String checksum = head.getHeaderField("x-amz-checksum-sha256");
            String type = head.getHeaderField("x-amz-checksum-type");
            byte[] digest = fullChecksum(checksum, type);
            if (digest != null) {
                return compare(expected, digest);
            }
        } finally {
            head.disconnect();
        }
        return verifyStream(key, version, sizeBytes, expected);
    }

    /** Составная или непригодная сумма требует чтения потока той же версии. */
    private static byte[] fullChecksum(String checksum, String type) {
        if (checksum == null || type != null && !"FULL_OBJECT".equals(type)) {
            return null;
        }
        try {
            byte[] digest = Base64.getDecoder().decode(checksum);
            return digest.length == 32 ? digest : null;
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private Status verifyStream(String key, String version, long sizeBytes, byte[] expected) throws IOException {
        HttpURLConnection get = client.version(key, version, SdkHttpMethod.GET);
        try (InputStream stream = get.getInputStream()) {
            if (!version.equals(get.getHeaderField("x-amz-version-id"))) {
                return Status.VERIFYING;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[16384];
            long count = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                count += read;
                if (count > sizeBytes) {
                    return Status.VERIFYING;
                }
                digest.update(buffer, 0, read);
            }
            return count == sizeBytes ? compare(expected, digest.digest()) : Status.VERIFYING;
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        } finally {
            get.disconnect();
        }
    }

    private static Status compare(byte[] expected, byte[] actual) {
        return MessageDigest.isEqual(expected, actual) ? Status.CONFIRMED : Status.INTEGRITY_FAILURE;
    }
}
