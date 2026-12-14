package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.ATTESTATION_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Проверяет клиент по локальному HTTP, без интернета, сертификатов пользователя и системных часов. */
class AndroidRevocationListTest {
    private static final Instant START = Instant.parse("2000-01-01T00:00:00Z");
    private static final String VALID = """
        {"entries":{"f1":{"status":"REVOKED","expires":"2030-01-01","reason":"SOFTWARE_FLAW","comment":"test"}}}
        """;

    private final AtomicInteger requests = new AtomicInteger();
    private final Clock clock = mock(Clock.class);
    private final CountDownLatch releaseBody = new CountDownLatch(1);
    private HttpServer server;
    private AndroidRevocationList revocations;
    private List<X509Certificate> chain;
    private volatile String body = VALID;
    private volatile String cacheControl = "public, max-age=60";
    private volatile int age;
    private volatile int status = 200;
    private volatile boolean stall;

    /** Провайдер получает только запрос общего списка, а не идентификаторы проверяемого устройства. */
    @BeforeEach
    void start() throws Exception {
        when(clock.instant()).thenReturn(START);
        chain = List.of(certificate(0x10), certificate(0xab));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/status", this::respond);
        server.start();
        revocations = client(Duration.ofSeconds(5));
    }

    private AndroidRevocationList client(Duration timeout) {
        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/status");
        return new AndroidRevocationList(
            new AndroidRevocationClient(HttpClient.newHttpClient(), endpoint, clock, timeout), clock);
    }

    @AfterEach
    void stop() {
        releaseBody.countDown();
        server.stop(0);
        revocations.close();
    }

    /** Проверяет нижний регистр hex, включая цифры без букв, и последний сертификат пути. */
    @ParameterizedTest
    @ValueSource(strings = {
        "{\"entries\":{\"10\":{\"status\":\"REVOKED\"}}}",
        "{\"entries\":{\"ab\":{\"status\":\"SUSPENDED\"}}}"
    })
    void rejectsListedCertificate(String response) {
        body = response;
        expectFailure(DEVICE_ATTESTATION_FAILED);
    }

    /** После истечения снимка сбой не даёт разрешения. Следующий вызов заново получает статус. */
    @Test
    void respectsAgeAndRefreshesAtBoundaryWithoutStaleFallback() {
        age = 45;
        revocations.check(chain);
        status = 503;
        when(clock.instant()).thenReturn(START.plusSeconds(14));
        revocations.check(chain);
        assertThat(requests.get()).isEqualTo(1);

        when(clock.instant()).thenReturn(START.plusSeconds(15));
        expectFailure(ATTESTATION_UNAVAILABLE);
        status = 200;
        body = "{\"entries\":{\"ab\":{\"status\":\"REVOKED\"}}}";
        expectFailure(DEVICE_ATTESTATION_FAILED);
        assertThat(requests.get()).isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-cache, max-age=60", "max-age=60, no-store", "private", "max-age=0", ""})
    void doesNotReuseWithoutPermission(String policy) {
        cacheControl = policy;
        revocations.check(chain);
        revocations.check(chain);
        assertThat(requests.get()).isEqualTo(2);
    }

    @Test
    void rejectsAlreadyStaleResponse() {
        age = 60;
        expectFailure(ATTESTATION_UNAVAILABLE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"max-age=-1", "max-age=xyz", "max-age=60, max-age=120"})
    void rejectsInvalidLifetime(String policy) {
        cacheControl = policy;
        expectFailure(ATTESTATION_UNAVAILABLE);
    }

    /** Повреждение любой записи делает непригодным весь ответ. */
    @ParameterizedTest
    @ValueSource(strings = {
        "", "{", "{}", "{\"entries\":[]}", "{\"entries\":{}}", VALID + "{}",
        "{\"entries\":{\"ab\":{}}}", "{\"entries\":{\"ab\":{\"status\":\"GOOD\"}}}",
        "{\"entries\":{\"0ab\":{\"status\":\"REVOKED\"}}}",
        "{\"entries\":{\"ff\":{\"status\":\"REVOKED\",\"status\":\"SUSPENDED\"}}}",
        "{\"entries\":{\"ff\":{\"status\":\"REVOKED\",\"expires\":\"2025-02-29\"}}}",
        "{\"entries\":{\"ff\":{\"status\":\"REVOKED\",\"comment\":42}}}"
    })
    void rejectsInvalidResponse(String invalid) {
        body = invalid;
        expectFailure(ATTESTATION_UNAVAILABLE);
    }

    @Test
    void rejectsRedirectWithoutFollowingIt() {
        status = 302;
        expectFailure(ATTESTATION_UNAVAILABLE);
        assertThat(requests.get()).isEqualTo(1);
    }

    /** Сервер отправляет заголовки сразу, затем удерживает тело до завершения проверки. */
    @Test
    void deadlineIncludesBody() throws Exception {
        stall = true;
        try (AndroidRevocationList shortDeadline = client(Duration.ofSeconds(1));
             ExecutorService worker = Executors.newSingleThreadExecutor()) {
            Future<?> check = worker.submit(() -> assertThatThrownBy(() -> shortDeadline.check(chain))
                .isInstanceOfSatisfying(DeviceVerificationException.class,
                    failure -> assertThat(failure.reason()).isEqualTo(ATTESTATION_UNAVAILABLE)));
            try {
                check.get(4, TimeUnit.SECONDS);
                assertThat(requests.get()).isEqualTo(1);
            } finally {
                releaseBody.countDown();
            }
        }
    }

    @Test
    void parallelChecksShareOneRefresh() throws Exception {
        assertThat(requests.get()).isZero();
        cacheControl = "no-store";
        stall = true;
        // Пока все восемь проверок не запросили текущий снимок, сервер удерживает тело ответа.
        CountDownLatch readers = new CountDownLatch(8);
        when(clock.instant()).thenAnswer(invocation -> {
            readers.countDown();
            if (readers.getCount() == 0) {
                releaseBody.countDown();
            }
            return START;
        });
        try (ExecutorService workers = Executors.newFixedThreadPool(8)) {
            List<Future<Void>> results = workers.invokeAll(Collections.nCopies(8, () -> {
                revocations.check(chain);
                return null;
            }), 10, TimeUnit.SECONDS);
            for (Future<Void> result : results) {
                result.get();
            }
        }
        assertThat(requests.get()).isEqualTo(1);
    }

    private void expectFailure(Reason expected) {
        assertThatThrownBy(() -> revocations.check(chain))
            .isInstanceOfSatisfying(DeviceVerificationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(expected));
    }

    /** Имитирует Google status, включая незавершённое тело и перенаправление. */
    private void respond(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        try (exchange) {
            byte[] content = body.getBytes(StandardCharsets.UTF_8);
            if (!cacheControl.isEmpty()) {
                exchange.getResponseHeaders().set("Cache-Control", cacheControl);
            }
            exchange.getResponseHeaders().set("Age", Integer.toString(age));
            if (status == 302) {
                exchange.getResponseHeaders().set("Location", "/status");
            }
            exchange.sendResponseHeaders(status, content.length);
            if (stall) {
                exchange.getResponseBody().flush();
                try {
                    releaseBody.await(8, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.getResponseBody().write(content);
        }
    }

    /** Создаёт реальный X.509 с заданным серийным номером. Проверку самого пути выполняют отдельные тесты. */
    private static X509Certificate certificate(long serial) throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("EC").generateKeyPair();
        X500Name name = new X500Name("CN=Test");
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(serial),
            Date.from(START), Date.from(START.plusSeconds(3600)), name, key.getPublic());
        return new JcaX509CertificateConverter().getCertificate(
            builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(key.getPrivate())));
    }
}
