package io.github.returnaction.fitness.videoproof.processing.storage;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.INTEGRITY_FAILED;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.S3_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.TIMEOUT;

import io.github.returnaction.fitness.videoproof.playback.dto.PlaybackResponse;
import io.github.returnaction.fitness.videoproof.playback.exception.PlaybackNotFoundException;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSource;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingSource.Part;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;

/** Потоковая сборка исходника и подтверждение неизменяемой версии MP4 в том же бакете. */
@Component
@RequiredArgsConstructor
public class PlaybackStorage {
    private static final Set<String> ENCRYPTION = Set.of("AES256", "aws:kms", "aws:kms:dsse");
    private static final String VERSION = "x-amz-version-id";
    private static final String SUBMISSION = "x-amz-meta-submission-id";
    private static final String DURATION = "x-amz-meta-duration-ms";
    private static final String SIZE = "x-amz-meta-size-bytes";
    private static final String HASH = "x-amz-meta-sha256";
    private final ProcessingS3Client processingS3Client;

    /** Проверяет доступность версии через HEAD без чтения и дополнительной копии видео. */
    public PlaybackResponse issueLink(UUID submissionId, PlaybackAsset asset, Instant deadline) {
        SdkHttpRequest head = processingS3Client.request(SdkHttpMethod.HEAD, asset.objectKey())
            .putRawQueryParameter("versionId", asset.objectVersion()).build();
        HttpResponse<byte[]> response = processingS3Client.send(head, HttpRequest.BodyPublishers.noBody(),
            HttpResponse.BodyHandlers.replacing(new byte[0]), deadline);
        HttpHeaders headers = response.headers();
        if (response.statusCode() == 404) {
            throw new PlaybackNotFoundException();
        }
        if (!asset.objectVersion().equals(headers.firstValue(VERSION).orElse(""))
            || !ENCRYPTION.contains(headers.firstValue("x-amz-server-side-encryption").orElse(""))
            || !"video/mp4".equals(headers.firstValue("Content-Type").orElse(""))
            || !submissionId.toString().equals(headers.firstValue(SUBMISSION).orElse(""))
            || !Long.toString(asset.sizeBytes()).equals(headers.firstValue("Content-Length").orElse(""))
            || !asset.sha256().equals(headers.firstValue(HASH).orElse(""))) {
            throw new ProcessingFailure(INTEGRITY_FAILED);
        }
        return processingS3Client.signPlayback(asset, deadline);
    }

    /** Скачивает только принятую версию MP4, сверяя размер и SHA-256 с записью Video Proof. */
    public void download(PlaybackAsset asset, Path target, Instant deadline) {
        try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
            HttpResponse<byte[]> response = read(asset.objectKey(), asset.objectVersion(), asset.sizeBytes(),
                output, deadline);
            if (!hash(response).equals(asset.sha256())) {
                throw new ProcessingFailure(INTEGRITY_FAILED);
            }
        } catch (IOException storage) {
            throw ProcessingFailure.localIo(storage);
        }
    }

    /** Дописывает каждую подтверждённую версию в порядке манифеста. Обрыв соединения допускает повтор. */
    public void download(ProcessingSource source, Path target, Instant deadline) {
        try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
            for (Part part : source.parts()) {
                HttpResponse<byte[]> response = read(part.objectKey(), part.objectVersion(), part.sizeBytes(),
                    output, deadline);
                if (!hash(response).equals(part.sha256())) {
                    throw new ProcessingFailure(INTEGRITY_FAILED);
                }
            }
        } catch (IOException storage) {
            throw ProcessingFailure.localIo(storage);
        }
    }

    /** Проверяет ключи старших попыток первыми. Неопределённый ответ не разрешает выбрать более старую. */
    public Optional<PlaybackAsset> recover(ProcessingClaim claim, ProcessingSource source, Instant deadline) {
        int latest = claim.reconciling() ? claim.attemptCount() : claim.attemptCount() - 1;
        boolean invalid = false;
        for (int attempt = latest; attempt > 0; attempt--) {
            String key = key(claim.jobId(), attempt);
            try {
                String version = processingS3Client.version(key, deadline);
                if (version != null) {
                    return Optional.of(verify(key, version, source, deadline));
                }
            } catch (ProcessingFailure failure) {
                if (failure.error() != INTEGRITY_FAILED) {
                    throw afterPut(failure);
                }
                invalid = true;
            }
        }
        if (invalid) {
            throw new ProcessingFailure(INTEGRITY_FAILED);
        }
        return Optional.empty();
    }

    /** Выполняет условный PUT и принимает только прочитанную заново версию с теми же параметрами. */
    public PlaybackAsset save(ProcessingClaim claim, ProcessingSource source, Path playback, long durationMs,
                              Instant deadline) {
        String key = key(claim.jobId(), claim.attemptCount());
        try {
            long length = Files.size(playback);
            byte[] digest = digest(playback);
            String sha256 = HexFormat.of().formatHex(digest);
            SdkHttpRequest put = processingS3Client.request(SdkHttpMethod.PUT, key)
                .putHeader("If-None-Match", "*")
                .putHeader("Content-Type", "video/mp4")
                .putHeader("x-amz-checksum-sha256", Base64.getEncoder().encodeToString(digest))
                .putHeader(SUBMISSION, source.submissionId().toString())
                .putHeader(SIZE, Long.toString(length))
                .putHeader(HASH, sha256)
                .putHeader(DURATION, Long.toString(durationMs)).build();
            HttpResponse<byte[]> response = processingS3Client.send(put, HttpRequest.BodyPublishers.ofFile(playback),
                HttpResponse.BodyHandlers.replacing(new byte[0]), deadline);
            String version = response.headers().firstValue(VERSION).orElse("");
            if (version.isBlank() || "null".equals(version.strip())) {
                throw new ProcessingFailure(S3_UNAVAILABLE, true);
            }
            PlaybackAsset verified;
            try {
                verified = verify(key, version, source, deadline);
            } catch (ProcessingFailure failure) {
                throw afterPut(failure);
            }
            if (verified.sizeBytes() != length || verified.durationMs() != durationMs
                || !sha256.equals(verified.sha256())) {
                throw new ProcessingFailure(INTEGRITY_FAILED);
            }
            return verified;
        } catch (IOException storage) {
            throw ProcessingFailure.localIo(storage);
        }
    }

    /** После записи временная ошибка чтения требует сверки, даже если исчерпан лимит сборок. */
    private static ProcessingFailure afterPut(ProcessingFailure failure) {
        return failure.error() == S3_UNAVAILABLE || failure.error() == TIMEOUT
            ? new ProcessingFailure(failure.error(), true) : failure;
    }

    /** Объект создан сборщиком после проверки медиа. При восстановлении сверяет его метаданные с байтами. */
    private PlaybackAsset verify(String key, String version, ProcessingSource source, Instant deadline) {
        HttpResponse<byte[]> response = read(key, version, null, OutputStream.nullOutputStream(), deadline);
        HttpHeaders headers = response.headers();
        long length = size(headers);
        long duration;
        try {
            duration = Long.parseLong(headers.firstValue(DURATION).orElse(""));
        } catch (NumberFormatException invalid) {
            throw new ProcessingFailure(INTEGRITY_FAILED);
        }
        String digest = hash(response);
        if (!"video/mp4".equals(headers.firstValue("Content-Type").orElse(""))
            || !source.submissionId().toString().equals(headers.firstValue(SUBMISSION).orElse(""))
            || length <= 0 || !Long.toString(length).equals(headers.firstValue(SIZE).orElse(""))
            || !digest.equals(headers.firstValue(HASH).orElse(""))
            || duration <= 0 || !source.acceptsPlaybackDuration(duration)) {
            throw new ProcessingFailure(INTEGRITY_FAILED);
        }
        return new PlaybackAsset(key, version, length, digest, duration);
    }

    /** Проверяет размер части до записи на диск. HTTP-клиент требует полное тело Content-Length. */
    private HttpResponse<byte[]> read(String key, String version, @Nullable Long partSize,
                                      OutputStream output, Instant deadline) {
        SdkHttpRequest get = processingS3Client.request(SdkHttpMethod.GET, key)
            .putRawQueryParameter("versionId", version).build();
        MessageDigest digest = sha256();
        return processingS3Client.send(get, HttpRequest.BodyPublishers.noBody(), info -> {
            HttpHeaders headers = info.headers();
            if (!version.equals(headers.firstValue(VERSION).orElse(""))
                || !ENCRYPTION.contains(headers.firstValue("x-amz-server-side-encryption").orElse(""))
                || size(headers) < 0) {
                throw new ProcessingFailure(S3_UNAVAILABLE);
            }
            if (partSize != null && partSize != size(headers)) {
                throw new ProcessingFailure(INTEGRITY_FAILED);
            }
            return BodySubscribers.mapping(BodySubscribers.ofByteArrayConsumer(chunk ->
                chunk.ifPresent(bytes -> write(output, digest, bytes))), ignored -> digest.digest());
        }, deadline);
    }

    /** Сбой локальной записи отличается от сетевого обрыва при скачивании. */
    private static void write(OutputStream output, MessageDigest digest, byte[] bytes) {
        try {
            output.write(bytes);
            digest.update(bytes);
        } catch (IOException storage) {
            throw ProcessingFailure.localIo(storage);
        }
    }

    /** Читает заявленный размер. Неизвестный размер не доказывает порчу объекта. */
    private static long size(HttpHeaders headers) {
        return headers.firstValueAsLong("Content-Length").orElse(-1);
    }

    /** Тело ответа на GET в адаптере содержит только вычисленный хеш. */
    private static String hash(HttpResponse<byte[]> response) {
        return HexFormat.of().formatHex(response.body());
    }

    /** Ключ зависит только от серверного ID и номера запуска. */
    private static String key(UUID jobId, int attempt) {
        return "v1/playback/" + jobId + "/" + attempt + ".mp4";
    }

    /** Вычисляет сумму для подписанных метаданных PUT без загрузки видео в память. */
    private static byte[] digest(Path file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = new DigestInputStream(Files.newInputStream(file), digest)) {
            input.transferTo(OutputStream.nullOutputStream());
        }
        return digest.digest();
    }

    /** Для каждой версии вычисляется отдельная контрольная сумма. */
    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
