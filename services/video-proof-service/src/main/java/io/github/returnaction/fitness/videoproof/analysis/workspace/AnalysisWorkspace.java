package io.github.returnaction.fitness.videoproof.analysis.workspace;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.PushUpEstimate;
import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.storage.PlaybackStorage;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Передаёт один проверенный MP4 локальному анализатору. Каталоги FFmpeg не затрагивает. */
@Component
@Slf4j
public class AnalysisWorkspace {
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private static final Duration POLL = Duration.ofMillis(100);
    private static final int MAX_BYTES = 1024;
    // На некоторых ОС закрытие второго дескриптора в одной JVM снимает файловую блокировку первого.
    private static final Semaphore SLOT = new Semaphore(1);
    private final Path root;
    private final Path video;
    private final Path request;
    private final Path temporaryRequest;
    private final Path running;
    private final Path result;
    private final PlaybackStorage playbackStorage;
    private final Clock clock;

    /** Папки обмена готовятся до запуска контейнера. Без них анализ временно недоступен. */
    public AnalysisWorkspace(ProcessingProperties processingProperties, PlaybackStorage playbackStorage, Clock clock) {
        root = Path.of(processingProperties.workDir()).resolve("ai");
        video = root.resolve("in/input.mp4");
        request = root.resolve("in/request.json");
        temporaryRequest = root.resolve("in/request.tmp");
        running = root.resolve("out/running");
        result = root.resolve("out/result.json");
        this.playbackStorage = playbackStorage;
        this.clock = clock;
    }

    /** Карточку можно открыть только после завершённого анализа или при отключённом ИИ. */
    public CountPushUpsResponse count(PlaybackAsset asset) {
        CountPushUpsResponse response = tryUseSlot(asset);
        if (response == null) {
            throw Status.RESOURCE_EXHAUSTED.asRuntimeException();
        }
        return response;
    }

    /** Завершает уборку после прерывания или перезапуска, в том числе при выключении анализа. */
    @Scheduled(fixedDelayString = "${video-proof.processing.recovery-delay}")
    public void recover() {
        if (Files.exists(video, NOFOLLOW_LINKS) || Files.exists(result, NOFOLLOW_LINKS)) {
            try {
                tryUseSlot(null);
            } catch (StatusRuntimeException unavailable) {
                log.warn("Video analysis cleanup pending, status={}", unavailable.getStatus().getCode());
            }
        }
    }

    /** Без нового видео только убирает остатки. При занятом слоте и фоновой уборке возвращает null. */
    private @Nullable CountPushUpsResponse tryUseSlot(@Nullable PlaybackAsset asset) {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS) || !Files.isDirectory(root.resolve("in"), NOFOLLOW_LINKS)
            || !Files.isDirectory(root.resolve("out"), NOFOLLOW_LINKS)) {
            throw Status.UNAVAILABLE.asRuntimeException();
        }
        if (!SLOT.tryAcquire()) {
            return null;
        }
        try (FileChannel channel = FileChannel.open(root.resolve("workspace.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, NOFOLLOW_LINKS);
             FileLock lock = channel.tryLock()) {
            if (lock == null || !clean()) {
                return null;
            }
            if (asset == null) {
                return null;
            }
            try {
                return analyze(asset);
            } finally {
                if (!clean()) {
                    awaitStop();
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw Status.UNAVAILABLE.asRuntimeException();
        } catch (StatusRuntimeException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            log.warn("Video analysis unavailable, error_type={}", failure.getClass().getName());
            throw Status.UNAVAILABLE.asRuntimeException();
        } finally {
            SLOT.release();
        }
    }

    /** Сначала отзывает запрос. Worker повторно сверяет ID после создания running и до открытия MP4. */
    private boolean clean() throws IOException {
        Files.deleteIfExists(request);
        if (!Files.notExists(running, NOFOLLOW_LINKS)) {
            return false;
        }
        Files.deleteIfExists(video);
        Files.deleteIfExists(temporaryRequest);
        Files.deleteIfExists(result);
        return true;
    }

    /** При долгой остановке оставляет файлы планировщику. Следующий вызов тоже проверит running. */
    private void awaitStop() throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 10; attempt++) {
            Thread.sleep(POLL);
            if (clean()) {
                return;
            }
        }
        log.warn("Video analysis cleanup pending worker stop");
    }

    /** Публикует случайный ID попытки атомарно, только после проверки всех скачанных байтов. */
    private CountPushUpsResponse analyze(PlaybackAsset asset) throws IOException, InterruptedException {
        playbackStorage.download(asset, video, clock.instant().plusSeconds(60));
        String id = UUID.randomUUID().toString();
        Instant startBefore = clock.instant().plusSeconds(5);
        byte[] body = JSON.writeValueAsBytes(Map.of("requestId", id, "startBeforeMs", startBefore.toEpochMilli()));
        Files.write(temporaryRequest, body, StandardOpenOption.CREATE_NEW);
        Files.move(temporaryRequest, request, StandardCopyOption.ATOMIC_MOVE);
        return awaitEstimate(id, startBefore);
    }

    /** На запуск даём пять секунд. Лимит подсчёта относится только к работе над этим запросом. */
    private CountPushUpsResponse awaitEstimate(String id, Instant deadline) throws IOException, InterruptedException {
        boolean started = false;
        while (!Context.current().isCancelled()) {
            Instant now = clock.instant();
            // Worker сам проверяет startBeforeMs. Последний опрос может попасть за границу пяти секунд.
            if (!started && id.equals(readMarker())) {
                started = true;
                deadline = now.plus(Duration.ofMinutes(15));
            }
            if (started && !now.isBefore(deadline)) {
                throw Status.ABORTED.asRuntimeException();
            }
            // Сначала проверяем остановку, затем результат, который worker публикует до удаления running.
            boolean stopped = started && Files.notExists(running, NOFOLLOW_LINKS);
            if (Files.isRegularFile(result, NOFOLLOW_LINKS)) {
                JsonNode reply = JSON.readTree(readSmallFile(result));
                if (id.equals(reply.path("requestId").asString(null))) {
                    if (started && !clock.instant().isBefore(deadline)) {
                        throw Status.ABORTED.asRuntimeException();
                    }
                    return estimate(reply);
                }
            }
            if (stopped || (!started && !now.isBefore(deadline))) {
                throw Status.UNAVAILABLE.asRuntimeException();
            }
            Thread.sleep(POLL);
        }
        throw Status.UNAVAILABLE.asRuntimeException();
    }

    /** Быстрый подсчёт может завершиться между проверкой наличия маркера и его чтением. */
    private @Nullable String readMarker() throws IOException {
        if (!Files.isRegularFile(running, NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            return readSmallFile(running);
        } catch (NoSuchFileException completed) {
            return null;
        }
    }

    /** Не переходит по ссылкам в недоверенном каталоге контейнера и ограничивает размер чтения. */
    private static String readSmallFile(Path file) throws IOException {
        try (InputStream stream = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new IOException("Слишком большой ответ анализатора");
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }

    /** Сохраняет порядок порогов и отличает три нуля от отсутствующей оценки. */
    private static CountPushUpsResponse estimate(JsonNode reply) {
        String status = reply.path("status").asString(null);
        if ("TIMEOUT".equals(status) && reply.size() == 2) {
            throw Status.ABORTED.asRuntimeException();
        }
        JsonNode version = reply.path("version");
        if (!version.isString() || version.asString().isBlank()) {
            throw Status.UNAVAILABLE.asRuntimeException();
        }
        if ("NOT_RECOGNIZED".equals(status) && reply.size() == 3) {
            return CountPushUpsResponse.newBuilder().setNotRecognizedVersion(version.asString()).build();
        }
        JsonNode counts = reply.path("counts");
        if (reply.size() != 4 || !"OK".equals(status) || !counts.isArray() || counts.size() != 3) {
            throw Status.UNAVAILABLE.asRuntimeException();
        }
        PushUpEstimate.Builder estimate = PushUpEstimate.newBuilder().setCounterVersion(version.asString());
        for (JsonNode count : counts) {
            if (!count.isInt() || count.intValue() < 0) {
                throw Status.UNAVAILABLE.asRuntimeException();
            }
            estimate.addCandidateCounts(count.intValue());
        }
        return CountPushUpsResponse.newBuilder().setOk(estimate).build();
    }
}
