package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.ATTESTATION_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Проверяет всю цепочку по единому списку Google, без запросов по адресам из сертификатов. */
public class AndroidRevocationList implements AutoCloseable {
    private static final URI STATUS = URI.create("https://android.googleapis.com/attestation/status");
    // Ограничиваем буфер HTTP-ответа с запасом для роста списка (~190 КиБ в декабре 2026).
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private static final Pattern SERIAL = Pattern.compile("[1-9a-f][0-9a-f]*");
    private static final Set<String> REASONS = Set.of(
        "UNSPECIFIED", "KEY_COMPROMISE", "CA_COMPROMISE", "SUPERSEDED", "SOFTWARE_FLAW");

    private final HttpClient client;
    private final HttpRequest request;
    private final Clock clock;
    private final Duration timeout;
    private Snapshot cached;
    private CompletableFuture<Snapshot> pending;

    /** Создаёт клиент без обращения к сети при запуске сервиса. */
    public AndroidRevocationList(Clock clock, Duration timeout) {
        this(HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build(),
            STATUS, clock, timeout);
    }

    AndroidRevocationList(HttpClient client, URI endpoint, Clock clock, Duration timeout) {
        this.client = client;
        this.request = HttpRequest.newBuilder(endpoint).timeout(timeout).GET().build();
        this.clock = clock;
        this.timeout = timeout;
    }

    /** Отклоняет REVOKED и SUSPENDED, отличая их от недоступного или повреждённого списка. */
    public void check(List<X509Certificate> chain) {
        Snapshot snapshot;
        try {
            snapshot = current().get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        } catch (ExecutionException unavailable) {
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        }
        for (X509Certificate certificate : chain) {
            if (snapshot.serials().contains(certificate.getSerialNumber().toString(16))) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
        }
    }

    /** Параллельные проверки одного экземпляра ждут одну загрузку, включая получение всего тела. */
    private synchronized CompletableFuture<Snapshot> current() {
        Instant now = clock.instant();
        if (cached != null && now.isBefore(cached.expiresAt())) {
            return CompletableFuture.completedFuture(cached);
        }
        if (pending == null) {
            CompletableFuture<HttpResponse<byte[]>> exchange = client.sendAsync(request,
                BodyHandlers.limiting(BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES));
            CompletableFuture<Snapshot> refresh = exchange.thenApply(response -> parse(response, now))
                .orTimeout(timeout.toNanos(), TimeUnit.NANOSECONDS);
            pending = refresh;
            return refresh.whenComplete((snapshot, failure) -> {
                if (failure != null) {
                    exchange.cancel(true);
                }
                finish(snapshot);
            });
        }
        return pending;
    }

    /** Публикует только пригодный для повторного использования снимок. */
    private synchronized void finish(Snapshot snapshot) {
        cached = snapshot != null && clock.instant().isBefore(snapshot.expiresAt()) ? snapshot : null;
        pending = null;
    }

    /** При неполном ответе нельзя заключить, что отсутствующий в нём сертификат действителен. */
    private Snapshot parse(HttpResponse<byte[]> response, Instant started) {
        if (response.statusCode() != 200) {
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        }
        JsonNode root = JSON.readTree(response.body());
        JsonNode entries = root.path("entries");
        if (root.size() != 1 || !entries.isObject() || entries.isEmpty()) {
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        }
        for (Map.Entry<String, JsonNode> entry : entries.properties()) {
            if (!SERIAL.matcher(entry.getKey()).matches() || !validStatus(entry.getValue())) {
                throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
            }
        }
        return new Snapshot(Set.copyOf(entries.propertyNames()), expiresAt(response.headers(), started));
    }

    /** Проверяет поля по схеме Android Key Attestation, включая необязательные метаданные. */
    private static boolean validStatus(JsonNode entry) {
        if (!entry.has("status")) {
            return false;
        }
        for (Map.Entry<String, JsonNode> field : entry.properties()) {
            String value = field.getValue().stringValue();
            if (value == null) {
                return false;
            }
            boolean valid = switch (field.getKey()) {
                case "status" -> value.equals("REVOKED") || value.equals("SUSPENDED");
                case "reason" -> REASONS.contains(value);
                case "expires" -> LocalDate.parse(value).toString().equals(value);
                case "comment" -> value.codePointCount(0, value.length()) <= 140;
                default -> false;
            };
            if (!valid) {
                return false;
            }
        }
        return true;
    }

    /** Учитывает возраст у посредника и время загрузки. Без срока не переиспользует ответ. */
    private Instant expiresAt(HttpHeaders headers, Instant started) {
        String control = String.join(",", headers.allValues("Cache-Control")).toLowerCase(Locale.ROOT);
        long maxAge = -1;
        boolean reusable = true;
        for (String part : control.split(",")) {
            String[] directive = part.trim().split("=", 2);
            switch (directive[0].trim()) {
                case "no-store", "no-cache", "private" -> reusable = false;
                case "max-age" -> {
                    if (maxAge >= 0 || directive.length != 2 || !directive[1].trim().matches("[0-9]+")) {
                        throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
                    }
                    maxAge = Long.parseLong(directive[1].trim());
                }
                default -> {
                    // Другие директивы, например public, не задают срок хранения.
                }
            }
        }
        if (maxAge <= 0) {
            return Instant.MIN;
        }
        long age = headers.firstValueAsLong("Age").orElse(0);
        Instant date = headers.firstValue("Date")
            .map(value -> ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
            .orElse(started);
        Instant origin = started.minusSeconds(age);
        Instant expires = (date.isBefore(origin) ? date : origin).plusSeconds(maxAge);
        if (age < 0 || !clock.instant().isBefore(expires)) {
            throw new DeviceVerificationException(ATTESTATION_UNAVAILABLE);
        }
        return reusable ? expires : Instant.MIN;
    }

    @Override
    public void close() {
        client.close();
    }

    /** Серийные номера отозванных и приостановленных сертификатов до следующего обновления. */
    private record Snapshot(Set<String> serials, Instant expiresAt) {
    }
}
