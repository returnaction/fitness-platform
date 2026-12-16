package io.github.returnaction.fitness.videoproof.processing.storage;

import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.NO_SPACE;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.S3_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.processing.service.ProcessingError.TIMEOUT;
import static software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING;

import io.github.returnaction.fitness.videoproof.playback.dto.PlaybackResponse;
import io.github.returnaction.fitness.videoproof.processing.service.PlaybackAsset;
import io.github.returnaction.fitness.videoproof.processing.service.ProcessingFailure;
import io.github.returnaction.fitness.videoproof.upload.configuration.S3Properties;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodySubscribers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;
import software.amazon.awssdk.identity.spi.AwsCredentialsIdentity;

/** Подписывает обращения сборщика к закрытому бакету. Ограничивает время приёма всего тела ответа. */
@Component
final class ProcessingS3Client {
    private static final Duration OPERATION_TIMEOUT = Duration.ofSeconds(60);
    private static final int XML_LIMIT = 65536;
    private final HttpClient httpClient = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
        .version(HttpClient.Version.HTTP_1_1).connectTimeout(OPERATION_TIMEOUT).build();
    private final AwsV4HttpSigner signer = AwsV4HttpSigner.create();
    private final S3Properties s3Properties;
    private final ProcessingCredentials processingCredentials;
    private final Clock clock;
    private final boolean allowed;
    private final boolean playbackAllowed;

    ProcessingS3Client(S3Properties s3Properties, ProcessingCredentials processingCredentials,
                       Clock clock, Environment environment) {
        this.s3Properties = s3Properties;
        this.processingCredentials = processingCredentials;
        this.clock = clock;
        URI endpoint = s3Properties.endpoint();
        String[] profiles = environment.getActiveProfiles();
        if (profiles.length == 0) {
            profiles = environment.getDefaultProfiles();
        }
        boolean local = profiles.length == 1 && Set.of("local", "test").contains(profiles[0]);
        this.playbackAllowed = "https".equals(s3Properties.presignEndpoint().getScheme()) || local;
        this.allowed = "https".equals(endpoint.getScheme()) || local
            && s3Properties.pathStyle() && URI.create("http://127.0.0.1:19000").equals(endpoint);
    }

    /** Завершает оставшиеся сетевые операции при остановке контекста. */
    @PreDestroy
    void shutdown() {
        httpClient.shutdownNow();
    }

    /** Формирует внутренний URL бакета, адрес для выдачи ссылок телефону здесь не используется. */
    SdkHttpRequest.Builder request(SdkHttpMethod method, String key) {
        return SdkHttpRequest.builder().method(method)
            .uri(s3Properties.bucketUrl(s3Properties.endpoint()) + "/" + key);
    }

    /** Читает историю точного ключа. Второй объект уже нарушает уникальность версии. */
    @Nullable String version(String key, Instant deadline) {
        SdkHttpRequest history = request(SdkHttpMethod.GET, "")
            .putRawQueryParameter("versions", "").putRawQueryParameter("prefix", key)
            .putRawQueryParameter("max-keys", "2").build();
        HttpResponse<byte[]> response = send(history, HttpRequest.BodyPublishers.noBody(),
            HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), XML_LIMIT), deadline);
        return PlaybackHistory.version(response.body(), s3Properties.bucket(), key);
    }

    /** Подписывает заголовки PUT, включая обязательную контрольную сумму тела, и проверяет ответ. */
    HttpResponse<byte[]> send(SdkHttpRequest request, HttpRequest.BodyPublisher body,
                              BodyHandler<byte[]> success, Instant deadline) {
        boolean put = request.method() == SdkHttpMethod.PUT;
        AwsCredentialsIdentity credentials = credentials();
        SdkHttpRequest signed = signer.sign(builder -> builder.request(request).identity(credentials)
            .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "s3")
            .putProperty(AwsV4HttpSigner.REGION_NAME, s3Properties.region())
            .putProperty(AwsV4HttpSigner.PAYLOAD_SIGNING_ENABLED, !put)
            .putProperty(AwsV4HttpSigner.DOUBLE_URL_ENCODE, false)
            .putProperty(AwsV4HttpSigner.NORMALIZE_PATH, false)
        ).request();
        HttpRequest.Builder builder = HttpRequest.newBuilder(signed.getUri()).method(signed.method().name(), body);
        signed.headers().forEach((name, values) -> {
            if (!name.equalsIgnoreCase("host")) {
                builder.header(name, String.join(",", values));
            }
        });
        Duration remaining = Duration.between(clock.instant(), deadline);
        if (!remaining.isPositive()) {
            throw new ProcessingFailure(TIMEOUT);
        }
        Duration budget = remaining.compareTo(OPERATION_TIMEOUT) < 0 ? remaining : OPERATION_TIMEOUT;
        CompletableFuture<HttpResponse<byte[]>> exchange = httpClient.sendAsync(builder.timeout(budget).build(),
            info -> info.statusCode() == 200
                ? success.apply(info) : BodySubscribers.limiting(BodySubscribers.ofByteArray(), XML_LIMIT));
        try {
            HttpResponse<byte[]> response = exchange.get(budget.toNanos(), TimeUnit.NANOSECONDS);
            if (request.method() == SdkHttpMethod.HEAD && response.statusCode() == 404) {
                return response;
            }
            if (response.statusCode() != 200) {
                if (response.statusCode() == 507 || PlaybackHistory.noSpace(response.body())) {
                    throw new ProcessingFailure(NO_SPACE);
                }
                throw new ProcessingFailure(S3_UNAVAILABLE, put && (response.statusCode() >= 500
                    || response.statusCode() == 412 || response.statusCode() == 409));
            }
            return response;
        } catch (ExecutionException failed) {
            for (Throwable cause = failed.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof ProcessingFailure failure) {
                    throw failure;
                }
            }
            throw new ProcessingFailure(S3_UNAVAILABLE, put);
        } catch (TimeoutException expired) {
            throw new ProcessingFailure(clock.instant().isBefore(deadline) ? S3_UNAVAILABLE : TIMEOUT, put);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ProcessingFailure(S3_UNAVAILABLE, put);
        } finally {
            exchange.cancel(true);
        }
    }

    /** Подписывает GET одной версии, оставляя клиенту возможность повторять Range-запросы. */
    PlaybackResponse signPlayback(PlaybackAsset asset, Instant deadline) {
        Instant now = clock.instant();
        if (!playbackAllowed || !now.isBefore(deadline)) {
            throw new ProcessingFailure(S3_UNAVAILABLE);
        }
        Instant start = now.truncatedTo(ChronoUnit.SECONDS);
        Duration lifetime = Duration.ofSeconds(Math.min(300, s3Properties.presignTtlSeconds()));
        String bucket = s3Properties.bucketUrl(s3Properties.presignEndpoint());
        SdkHttpRequest get = SdkHttpRequest.builder()
            .method(SdkHttpMethod.GET)
            .uri(bucket + "/" + asset.objectKey())
            .putRawQueryParameter("versionId", asset.objectVersion())
            .build();
        SdkHttpRequest signed = signer.sign(request -> request.identity(credentials())
            .request(get)
            .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "s3")
            .putProperty(AwsV4HttpSigner.REGION_NAME, s3Properties.region())
            .putProperty(AwsV4HttpSigner.AUTH_LOCATION, QUERY_STRING)
            .putProperty(AwsV4HttpSigner.SIGNING_CLOCK, Clock.fixed(start, ZoneOffset.UTC))
            .putProperty(AwsV4HttpSigner.EXPIRATION_DURATION, lifetime)
            .putProperty(AwsV4HttpSigner.PAYLOAD_SIGNING_ENABLED, false)
            .putProperty(AwsV4HttpSigner.DOUBLE_URL_ENCODE, false)
            .putProperty(AwsV4HttpSigner.NORMALIZE_PATH, false)
        ).request();
        return new PlaybackResponse(signed.getUri().toString(), start.plus(lifetime));
    }

    /** Не заменяет недоступные ключи сборки учётной записью загрузки 029. */
    private AwsCredentialsIdentity credentials() {
        if (!allowed) {
            throw new ProcessingFailure(S3_UNAVAILABLE);
        }
        return processingCredentials.load().orElseThrow(() -> new ProcessingFailure(S3_UNAVAILABLE));
    }
}
