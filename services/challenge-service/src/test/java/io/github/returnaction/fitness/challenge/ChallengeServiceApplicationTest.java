package io.github.returnaction.fitness.challenge;

import io.github.returnaction.fitness.challenge.publication.grpc.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeCreationOperationState;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeCreationOperationRepository;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChallengeServiceApplicationTest {

    @MockitoBean
    private CoinReservationClient coinReservationClient;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
    }


    @LocalServerPort
    private int port;

    @Test
    @Transactional
    void roundTripsNewPublicationOperation(@Autowired EntityManager entityManager,
                                          @Autowired ChallengeCreationOperationRepository operations) {
        UUID id = UUID.randomUUID();
        UUID author = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        byte[] fingerprint = {1, 2, 3};
        Instant now = Instant.parse("2026-11-30T12:00:00Z");
        entityManager.persist(new ChallengeCreationOperationEntity(id, author, key, fingerprint,
            challenge, "{}", now));
        UUID secondAuthor = UUID.randomUUID();
        UUID secondOperation = UUID.randomUUID();
        entityManager.persist(new ChallengeCreationOperationEntity(secondOperation, secondAuthor, key,
            fingerprint, UUID.randomUUID(), "{}", now));
        entityManager.flush();
        entityManager.clear();

        assertTrue(operations.findByCreatorAndKey(author, UUID.randomUUID()).isEmpty());
        assertEquals(secondOperation, operations.findByCreatorAndKey(secondAuthor, key).orElseThrow().getId());
        var stored = operations.findByCreatorAndKey(author, key).orElseThrow();
        assertEquals(id, stored.getId());
        assertEquals(author, stored.getCreatorUserId());
        assertEquals(key, stored.getIdempotencyKey());
        assertArrayEquals(fingerprint, stored.getRequestFingerprint());
        assertEquals(challenge, stored.getChallengeId());
        assertEquals("{}", stored.getPublicationPayload());
        assertEquals(ChallengeCreationOperationState.PENDING_RESERVE, stored.getState());
        assertEquals(now, stored.getNextAttemptAt());
        assertEquals(0, stored.getAttemptCount());
        assertEquals(now, stored.getCreatedAt());
        assertEquals(now, stored.getUpdatedAt());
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
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
    }

    @Test
    void liquibaseCreatesChallengesTable() throws Exception {
        var result  = POSTGRES.execInContainer(
            "psql", "-U", POSTGRES.getUsername(), "-d", POSTGRES.getDatabaseName(),
            "-Atc", "SELECT EXISTS (SELECT FROM pg_tables WHERE schemaname = 'public' AND tablename = 'challenges')"
        );

        assertEquals(0, result.getExitCode(), result.getStderr());
        assertEquals("t", result.getStdout().trim());
    }


}
