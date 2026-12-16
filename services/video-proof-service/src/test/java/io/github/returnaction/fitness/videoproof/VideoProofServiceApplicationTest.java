package io.github.returnaction.fitness.videoproof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Objects;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет запуск сервиса и доступ к служебным маршрутам после миграции чистой базы. */
@Testcontainers
@ActiveProfiles("test")
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VideoProofServiceApplicationTest {

    @MockitoBean
    private ChallengeAccessClient challengeAccessClient;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("video_proof_test");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        // Liquibase может получить отдельное подключение из окружения процесса.
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @Autowired
    private DataSource dataSource;

    @Test
    void rejectsInvalidRowsAndAcceptsValidNullableCombinations() throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
            connection.setAutoCommit(false);
            try (InputStream stream = Objects.requireNonNull(
                    getClass().getResourceAsStream("/migration/verify-video-proof.sql"))) {
                sql.execute(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            } finally {
                connection.rollback();
            }
        }
    }

    @LocalServerPort
    private int port;

    @Test
    void requiresExplicitListenerStartAfterReadinessChecks(@Autowired SimpleMessageListenerContainer listener) {
        assertFalse(listener.isAutoStartup());
    }

    @Test
    void healthIsAvailableAndOtherRequestsAreDenied() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> health = client.send(request("/actuator/health"),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertNotNull(health.headers().firstValue("X-Request-Id").orElse(null));
            HttpResponse<String> denied = client.send(request("/unknown"), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, denied.statusCode());
            assertNotNull(denied.headers().firstValue("X-Request-Id").orElse(null));
            HttpResponse<String> metrics = client.send(request("/actuator/prometheus"),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, metrics.statusCode());
            assertTrue(metrics.body().contains("jvm_memory"));
            HttpResponse<String> env = client.send(request("/actuator/env"), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, env.statusCode());
        }
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
    }
}
