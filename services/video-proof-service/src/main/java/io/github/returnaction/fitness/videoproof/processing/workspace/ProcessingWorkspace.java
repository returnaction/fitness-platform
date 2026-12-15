package io.github.returnaction.fitness.videoproof.processing.workspace;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import io.github.returnaction.fitness.videoproof.processing.configuration.ProcessingProperties;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingClaim;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingError;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Файлы одного запуска в выделенных каталогах стенда. Имена не зависят от содержимого ответа. */
@Component
public class ProcessingWorkspace {
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private static final int MAX_JSON_BYTES = 1024;
    private static final Duration POLL_INTERVAL = Duration.ofMillis(100);
    private final Path input;
    private final Path output;
    private final Path request;
    private final Path temporaryRequest;
    private final Path result;
    private final Clock clock;

    /** Каталоги заранее подготовлены оператором и смонтированы в контейнер. */
    public ProcessingWorkspace(ProcessingProperties processingProperties, Clock clock) {
        Path root = Path.of(processingProperties.workDir());
        input = root.resolve("in");
        output = root.resolve("out");
        request = input.resolve("request.json");
        temporaryRequest = input.resolve("request.tmp");
        result = output.resolve("result.json");
        this.clock = clock;
    }

    /** Место последовательной записи подтверждённых частей до публикации запроса. */
    public Path source() {
        return input.resolve("source.mp4");
    }

    /** Только окончательное имя, которое скрипт присваивает после проверки файла. */
    public Path playback() {
        return output.resolve("playback.mp4");
    }

    /** Публикует запрос атомарно. До своего ответа или истечения срока занимает единственного потребителя. */
    public long assemble(ProcessingClaim claim) {
        try {
            requireTime(claim);
            byte[] body = JSON.writeValueAsBytes(Map.of("jobId", claim.jobId().toString(),
                "attemptCount", claim.attemptCount(), "deadlineAt", claim.leaseUntil().toString()));
            Files.write(temporaryRequest, body, StandardOpenOption.CREATE_NEW);
            Files.move(temporaryRequest, request, StandardCopyOption.ATOMIC_MOVE);
            return awaitDuration(claim);
        } catch (IOException failure) {
            throw ProcessingFailure.localIo(failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ProcessingFailure(ProcessingError.WORKER_UNAVAILABLE, true);
        }
    }

    /** Ответ для другого запуска не подтверждает остановку процессов. */
    private long awaitDuration(ProcessingClaim claim) throws IOException, InterruptedException {
        while (true) {
            Duration remaining = requireTime(claim);
            Reply reply = readReply(claim);
            if (reply != null) {
                requireTime(claim);
                ProcessingError error = reply.error();
                if (error != null) {
                    throw new ProcessingFailure(error);
                }
                if (!Files.isRegularFile(playback(), NOFOLLOW_LINKS) || Files.size(playback()) == 0) {
                    throw new ProcessingFailure(ProcessingError.WORKER_UNAVAILABLE);
                }
                return reply.durationMs();
            }
            Thread.sleep(remaining.compareTo(POLL_INTERVAL) < 0 ? remaining : POLL_INTERVAL);
        }
    }

    /** Поздний результат можно использовать только для уборки и фиксации NO_SPACE. */
    private Duration requireTime(ProcessingClaim claim) {
        Duration remaining = Duration.between(clock.instant(), claim.leaseUntil());
        if (!remaining.isPositive()) {
            throw new ProcessingFailure(ProcessingError.TIMEOUT, true);
        }
        return remaining;
    }

    /** Вызывается до приёма сообщений и после выхода обработчика, никогда параллельно с ним. */
    public boolean clean(Consumer<ProcessingClaim> recordNoSpace) {
        if (!Files.isDirectory(input, NOFOLLOW_LINKS) || !Files.isDirectory(output, NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            if (!Files.notExists(request, NOFOLLOW_LINKS)) {
                ProcessingClaim owner = readRequest();
                Reply reply = readReply(owner);
                if (reply == null) {
                    return false;
                }
                if (reply.error() == ProcessingError.NO_SPACE) {
                    recordNoSpace.accept(owner);
                }
                Files.delete(request);
            }
            Files.deleteIfExists(temporaryRequest);
            Files.deleteIfExists(source());
            Files.deleteIfExists(output.resolve("playback.part.mp4"));
            Files.deleteIfExists(playback());
            Files.deleteIfExists(output.resolve("result.tmp"));
            Files.deleteIfExists(output.resolve("no-space"));
            Files.deleteIfExists(result);
            return true;
        } catch (IOException | JacksonException | IllegalArgumentException | DateTimeParseException unavailable) {
            return false;
        }
    }

    /** Восстанавливает владельца из запроса Java после перезапуска приложения. */
    private ProcessingClaim readRequest() throws IOException {
        JsonNode node = readJson(request);
        JsonNode count = node.path("attemptCount");
        if (node.size() != 3 || !node.path("jobId").isString() || !node.path("deadlineAt").isString()
            || !count.isInt() || count.intValue() < 1 || count.intValue() > 5) {
            throw new IOException("Повреждён запрос сборки");
        }
        return new ProcessingClaim(UUID.fromString(node.get("jobId").asString()), count.intValue(),
            Instant.parse(node.get("deadlineAt").asString()));
    }

    /** Неизвестный код, дополнительные поля или неверный тип результата не считаются подтверждением. */
    private @Nullable Reply readReply(ProcessingClaim claim) {
        if (!Files.isRegularFile(result, NOFOLLOW_LINKS)) {
            return null;
        }
        JsonNode node;
        try {
            node = readJson(result);
        } catch (IOException | JacksonException unreadable) {
            return null;
        }
        JsonNode count = node.path("attemptCount");
        if (node.size() != 3 || !claim.jobId().toString().equals(node.path("jobId").asString(null))
            || !count.isInt() || count.intValue() != claim.attemptCount()) {
            return null;
        }
        JsonNode duration = node.path("durationMs");
        if (duration.isIntegralNumber() && duration.canConvertToLong() && duration.longValue() > 0) {
            return new Reply(duration.longValue(), null);
        }
        return switch (node.path("errorCode").asString("")) {
            case "TIMEOUT" -> new Reply(0, ProcessingError.TIMEOUT);
            case "NO_SPACE" -> new Reply(0, ProcessingError.NO_SPACE);
            case "INVALID_MEDIA" -> new Reply(0, ProcessingError.INVALID_MEDIA);
            case "WORKER_UNAVAILABLE" -> new Reply(0, ProcessingError.WORKER_UNAVAILABLE);
            default -> null;
        };
    }

    /** Ограничивает чтение служебных файлов и не переходит по ссылкам из контейнера. */
    private static JsonNode readJson(Path path) throws IOException {
        try (InputStream stream = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_JSON_BYTES + 1);
            if (bytes.length > MAX_JSON_BYTES) {
                throw new IOException("Превышен размер файла обмена");
            }
            return JSON.readTree(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        }
    }

    /** Ровно одна из двух форм ответа, длительность или причина ошибки. */
    private record Reply(long durationMs, @Nullable ProcessingError error) {
    }
}
