package io.github.returnaction.fitness.challenge.publication.client.catalog;

import io.github.returnaction.fitness.challenge.publication.exception.CatalogForbiddenException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnauthenticatedException;
import io.github.returnaction.fitness.challenge.publication.exception.CatalogUnavailableException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;

class ExerciseCatalogClientTest {

    private HttpServer server;
    private ExerciseCatalogClient client;
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> method = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();
    private int status = 200;
    private String body = """
        {"categories":[{"id":1,"code":"strength","name":"Strength","exercises":[
        {"id":2,"code":"squat","name":"Squat","description":"Exercise",
        "metric":"REPETITIONS","defaultVariationId":3,"variations":[
        {"id":3,"code":"standard","name":"Standard","description":"Variation",
        "instructions":"Stand up","minTarget":1,"maxTarget":100,"targetStep":1}]}]}]}
        """;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().toString());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        client = new ExerciseCatalogClient("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void sendsOneAuthorizedGetAndReadsTheFullCatalog() {
        ExerciseCatalogResponse response = client.getCatalog("test-token");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(method.get()).isEqualTo("GET");
        assertThat(path.get()).isEqualTo("/api/v1/exercise-catalog");
        assertThat(authorization.get()).isEqualTo("Bearer test-token");
        ExerciseCatalogResponse.Exercise exercise = response.categories().getFirst().exercises().getFirst();
        assertThat(exercise.id()).isEqualTo((short) 2);
        assertThat(exercise.metric()).isEqualTo("REPETITIONS");
        assertThat(exercise.variations().getFirst().instructions()).isEqualTo("Stand up");
        assertThat(exercise.variations().getFirst().targetStep()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource({"401,unauthenticated", "403,forbidden", "500,unavailable", "503,unavailable"})
    void convertsCatalogErrorsWithoutExposingToken(int responseStatus, String expected) {
        status = responseStatus;
        body = "{\"message\":\"test-token\"}";
        Class<? extends RuntimeException> type = switch (expected) {
            case "unauthenticated" -> CatalogUnauthenticatedException.class;
            case "forbidden" -> CatalogForbiddenException.class;
            default -> CatalogUnavailableException.class;
        };
        assertThatThrownBy(() -> client.getCatalog("test-token"))
            .isInstanceOf(type)
            .hasMessageNotContaining("test-token");
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void rejectsEmptyBody() {
        body = "";
        assertThatThrownBy(() -> client.getCatalog("test-token"))
            .isInstanceOf(CatalogUnavailableException.class);
    }

    @Test
    void reportsUnavailableWhenConnectionFails() {
        int port = server.getAddress().getPort();
        server.stop(0);
        client = new ExerciseCatalogClient("http://127.0.0.1:" + port);
        assertThatThrownBy(() -> client.getCatalog("test-token"))
            .isInstanceOf(CatalogUnavailableException.class);
    }

    @Test
    void doesNotLogBearerTokenOnSuccessOrCatalogError() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            client.getCatalog("test-secret-token");
            status = 500;
            body = "{\"message\":\"test-secret-token\"}";
            assertThatThrownBy(() -> client.getCatalog("test-secret-token"))
                .isInstanceOf(CatalogUnavailableException.class);
            assertThat(appender.list).allSatisfy(event -> {
                assertThat(event.getFormattedMessage()).doesNotContain("test-secret-token");
                if (event.getThrowableProxy() != null) {
                    assertThat(ch.qos.logback.classic.spi.ThrowableProxyUtil.asString(event.getThrowableProxy()))
                        .doesNotContain("test-secret-token");
                }
            });
        } finally {
            root.detachAppender(appender);
            appender.stop();
        }
    }
}
