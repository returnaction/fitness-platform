package io.github.returnaction.fitness.gateway;

import io.github.returnaction.fitness.gateway.security.session.SessionVerificationClient;
import io.github.returnaction.fitness.gateway.security.session.SessionVerificationUnavailableException;
import io.github.returnaction.fitness.gateway.timeout.RequestDeadline;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.ArgumentMatchers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import io.github.returnaction.fitness.gateway.routing.GatewayRoute;
import io.github.returnaction.fitness.gateway.routing.GatewayRouteCatalog;
import io.github.returnaction.fitness.gateway.routing.RouteAccess;
import io.github.returnaction.fitness.gateway.security.jwks.JwksInitializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterAll;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

/**
 * Проверяет JWT, CheckSession и проксирование каталога Gateway.
 *
 * <p>Spec 017 T003.4–T003.5: добавлены проверки маршрута Coins
 * (forwarding Bearer, канонический X-Request-Id, статус и тело ответа).</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class JwtValidationTest {

    private static final TestUpstream UPSTREAM = new TestUpstream();
    private static final TestUpstream ACCOUNTS = new TestUpstream();
    private static final TestUpstream COINS = new TestUpstream();
    private static final TestUpstream CHALLENGE = new TestUpstream();
    private static final TestUpstream VIDEO_PROOF = new TestUpstream();
    private static final TestUpstream MODERATION = new TestUpstream();
    private static final TestUpstream EXERCISE_CATALOG = new TestUpstream();

    @DynamicPropertySource
    static void upstream(DynamicPropertyRegistry registry) {
        registry.add("gateway.upstreams.services.IDENTITY.base-url", UPSTREAM::baseUrl);
        registry.add("gateway.upstreams.services.ACCOUNT.base-url", ACCOUNTS::baseUrl);
        registry.add("gateway.upstreams.services.COINS.base-url", COINS::baseUrl);
        registry.add("gateway.upstreams.services.CHALLENGE.base-url", CHALLENGE::baseUrl);
        registry.add("gateway.upstreams.services.VIDEO_PROOF.base-url", VIDEO_PROOF::baseUrl);
        registry.add("gateway.upstreams.services.MODERATION.base-url", MODERATION::baseUrl);
        registry.add("gateway.upstreams.services.EXERCISE_CATALOG.base-url", EXERCISE_CATALOG::baseUrl);
    }

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.close();
        ACCOUNTS.close();
        COINS.close();
        CHALLENGE.close();
        VIDEO_PROOF.close();
        MODERATION.close();
        EXERCISE_CATALOG.close();
    }

    @MockitoBean
    private SessionVerificationClient sessions;

    private static final Instant NOW = Instant.parse("2026-11-12T12:00:00Z");
    private static final ECKey KEY = key();
    @MockitoBean
    private JwksInitializer keys;
    @MockitoBean
    private Clock clock;
    @MockitoSpyBean(name = "jwtDecoder")
    private JwtDecoder decoder;
    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper mapper;

    private static ECKey key() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("trusted").generate();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @BeforeEach
    void configureTrustAndTime() throws Exception {
        UPSTREAM.calls.set(0);
        ACCOUNTS.calls.set(0);
        COINS.calls.set(0);
        CHALLENGE.calls.set(0);
        VIDEO_PROOF.calls.set(0);
        MODERATION.calls.set(0);
        VIDEO_PROOF.status.set(200);
        VIDEO_PROOF.responseBody.set("{\"result\":\"unchanged\"}");
        EXERCISE_CATALOG.calls.set(0);
        ACCOUNTS.status.set(200);
        COINS.status.set(200);
        EXERCISE_CATALOG.status.set(200);
        UPSTREAM.status.set(200);
        when(sessions.isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any())).thenReturn(true);
        when(keys.ready()).thenReturn(true);
        when(keys.findKey(KEY.getKeyID())).thenReturn(KEY.toECPublicKey());
        when(clock.instant()).thenReturn(NOW);
        clearInvocations(decoder);
        clearInvocations(sessions);
    }

    private Map<String, Object> claims() {
        var claims = new HashMap<String, Object>();
        claims.put("sub", UUID.randomUUID().toString());
        claims.put("sid", UUID.randomUUID().toString());
        claims.put("jti", UUID.randomUUID().toString());
        claims.put("iss", "test-identity");
        claims.put("aud", List.of("test-gateway"));
        claims.put("iat", NOW.getEpochSecond());
        claims.put("exp", NOW.plusSeconds(900).getEpochSecond());
        return claims;
    }

    private String sign(Map<String, Object> claims, ECKey signingKey, String kid) throws Exception {
        var token = new JWSObject(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(kid).build(), new Payload(claims));
        token.sign(new ECDSASigner(signingKey));
        return token.serialize();
    }

    private String sign(Map<String, Object> claims) throws Exception {
        return sign(claims, KEY, "trusted");
    }

    @Test
    void acceptsValidClaimsAndInclusiveIatNbfLifetimeBoundaries() throws Exception {
        var claims = claims();
        claims.put("nbf", NOW.getEpochSecond());
        claims.put("roles", List.of("UNKNOWN", "USER"));
        var jwt = decoder.decode(sign(claims));
        assertThat(jwt.getSubject()).isEqualTo(claims.get("sub"));
        assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plusSeconds(900));
        claims.remove("roles");
        assertThat(decoder.decode(sign(claims))).isNotNull();
        claims.put("roles", null);
        assertThat(decoder.decode(sign(claims))).isNotNull();
        claims.put("roles", List.of());
        assertThat(decoder.decode(sign(claims))).isNotNull();
    }

    @Test
    void rejectsMissingAndWrongTypesWithoutConverterDefaults() throws Exception {
        for (String name : List.of("sub", "sid", "jti", "iat", "exp", "iss", "aud")) {
            var absent = claims();
            absent.remove(name);
            var absentToken = sign(absent);
            assertThatThrownBy(() -> decoder.decode(absentToken)).as("missing " + name)
                    .isInstanceOf(JwtException.class);
            var invalid = claims();
            invalid.put(name, Map.of("invalid", true));
            var invalidToken = sign(invalid);
            assertThatThrownBy(() -> decoder.decode(invalidToken)).as("type " + name).isInstanceOf(JwtException.class);
        }
        for (Object roles : List.of("USER", List.of(1), Arrays.asList("USER", null))) {
            var invalid = claims();
            invalid.put("roles", roles);
            var token = sign(invalid);
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
        for (String field : List.of("sub", "sid", "jti")) {
            for (String value : List.of("1-1-1-1-1", "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA", "bad")) {
                var invalid = claims();
                invalid.put(field, value);
                var token = sign(invalid);
                assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
            }
        }
    }

    @Test
    void rejectsInvalidTimeIssuerAudienceAndSignature() throws Exception {
        for (var entry : Map.of(
                "iat", NOW.plusSeconds(1).getEpochSecond(),
                "exp", NOW.plusSeconds(901).getEpochSecond(),
                "nbf", NOW.plusSeconds(1).getEpochSecond(),
                "iss", "wrong",
                "aud", List.of("wrong"))
                .entrySet()) {
            var invalid = claims();
            invalid.put(entry.getKey(), entry.getValue());
            var token = sign(invalid);
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
        for (long expiry : List.of(NOW.getEpochSecond(), NOW.minusSeconds(1).getEpochSecond())) {
            var invalid = claims();
            invalid.put("iat", NOW.minusSeconds(10).getEpochSecond());
            invalid.put("exp", expiry);
            var token = sign(invalid);
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
        var wrongIssuer = sign(claims(), key(), "trusted");
        assertThatThrownBy(() -> decoder.decode(wrongIssuer)).isInstanceOf(JwtException.class);
        var unknownKid = sign(claims(), KEY, "unknown");
        assertThatThrownBy(() -> decoder.decode(unknownKid)).isInstanceOf(JwtException.class);
        var missingKid = sign(claims(), KEY, null);
        assertThatThrownBy(() -> decoder.decode(missingKid)).isInstanceOf(JwtException.class);
        var hs = new JWSObject(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("trusted").build(),
                new Payload(claims()));
        hs.sign(new MACSigner(new byte[32]));
        var hsToken = hs.serialize();
        assertThatThrownBy(() -> decoder.decode(hsToken)).isInstanceOf(JwtException.class);
    }

    @Test
    void publicOperationsAndEarlyErrorsNeverInvokeDecoder() throws Exception {
        var expired = claims();
        expired.put("exp", NOW.minusSeconds(1).getEpochSecond());
        try (var client = HttpClient.newHttpClient()) {
            for (var route : GatewayRouteCatalog.routes()) {
                if (route.access() != RouteAccess.PUBLIC) {
                    continue;
                }
                for (String token : List.of("", "malformed", sign(claims()), sign(expired))) {
                    assertThat(request(client, route.path(), token).statusCode()).isEqualTo(200);
                    assertAbsentHeaders(UPSTREAM.received.get(), "Authorization");
                }
            }
            assertThat(request(client, "/unknown", "bad").statusCode()).isEqualTo(404);
            assertThat(request(client, "/api/v1/auth/logout-all?x=1", "bad").statusCode()).isEqualTo(400);
            assertThat(UPSTREAM.calls.get()).isEqualTo(16);
        }
        verify(decoder, never()).decode(ArgumentMatchers.anyString());
        verify(sessions, never()).isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any());
    }

    @Test
    void protectedRouteForwardsOnlyAfterValidJwtAndActiveSession() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var invalid = request(client, "/api/v1/auth/logout-all", sign(claims(), KEY, "unknown"));
            assertThat(invalid.statusCode()).isEqualTo(401);
            assertThat(invalid.body()).contains("invalid_access_token", "requestId");
            assertThat(invalid.headers().firstValue("WWW-Authenticate")).contains("Bearer");
            verifyNoInteractions(sessions);
            assertThat(UPSTREAM.calls.get()).isZero();
            var valid = request(client, "/api/v1/auth/logout-all", sign(claims()));
            assertThat(valid.statusCode()).isEqualTo(200);
            assertThat(UPSTREAM.calls.get()).isEqualTo(1);
            assertThat(request(client, "/api/v1/auth/logout-all", "").statusCode()).isEqualTo(401);
            assertThat(UPSTREAM.calls.get()).isEqualTo(1);
        }
    }

    @Test
    void sessionInvalidOrUnavailableIsRejectedWithSameRequestId() throws Exception {
        var claims = claims();
        var user = (String) claims.get("sub");
        var session = (String) claims.get("sid");
        var requestId = new AtomicReference<String>();
        when(sessions.isActive(ArgumentMatchers.eq(user), ArgumentMatchers.eq(session), ArgumentMatchers.any(),
                ArgumentMatchers.any())).thenAnswer(invocation -> {
                    requestId.set(invocation.getArgument(2));
                    RequestDeadline deadline = invocation.getArgument(3);
                    assertThat(deadline.remainingNanos()).isPositive().isLessThanOrEqualTo(7_000_000_000L);
                    return false;
                });
        try (var client = HttpClient.newHttpClient()) {
            var invalid = request(client, "/api/v1/auth/logout-all", sign(claims));
            assertThat(invalid.statusCode()).isEqualTo(401);
            assertThat(invalid.headers().firstValue("X-Request-Id")).contains(requestId.get());
            assertThat(invalid.body()).contains(requestId.get(), "invalid_access_token");
            when(sessions.isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any()))
                    .thenThrow(new SessionVerificationUnavailableException("private transport diagnostics"));
            var failed = request(client, "/api/v1/auth/logout-all", sign(claims));
            assertThat(failed.statusCode()).isEqualTo(503);
            assertThat(failed.body()).contains("identity_unavailable").doesNotContain("private transport diagnostics");
            assertThat(UPSTREAM.calls.get()).isZero();
        }
    }

    @Test
    void forwardsCatalogOperationsToTheirOwnUpstreamWithOriginalHeadersAndBody() throws Exception {
        String token = sign(claims());
        String idempotencyKey = UUID.randomUUID().toString();
        String body = "{ \"value\" : \"исходное тело\" }";
        try (var client = HttpClient.newHttpClient()) {
            for (var route : GatewayRouteCatalog.routes()) {
                String routeId = UUID.randomUUID().toString();
                String path = route.path().replaceAll("\\{[a-zA-Z]+}", routeId);
                if (path.endsWith("/playback")) {
                    path += "?caseId=" + UUID.randomUUID();
                } else if (path.equals("/api/v1/moderation/review-cases")) {
                    path += "?limit=1&cursor=opaque_page_2";
                }
                boolean accountsRoute = route.path().equals("/api/v1/accounts/me");
                var target = switch (route.upstream()) {
                    case IDENTITY -> UPSTREAM;
                    case ACCOUNT -> ACCOUNTS;
                    case COINS -> COINS;
                    case CHALLENGE -> CHALLENGE;
                    case VIDEO_PROOF -> VIDEO_PROOF;
                    case MODERATION -> MODERATION;
                    case EXERCISE_CATALOG -> EXERCISE_CATALOG;
                };
                var other = accountsRoute ? UPSTREAM : ACCOUNTS;
                int otherCalls = other.calls.get();
                String requestBody = route.method().name().equals("GET")
                        || route.path().equals("/api/v1/coins/daily-reward/claims") ? "" : body;
                var outgoing = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .header("Idempotency-Key", idempotencyKey)
                        .header("X-Request-Id", "forged-id")
                        .header("X-User-Id", "forged-user")
                        .header("X-Device-Id", "test-device")
                        .header("X-Device-Signature", "test-signature")
                        .header("X-Roles", "ADMIN")
                        .header("Cookie", "client=private")
                        .header("Forwarded", "for=203.0.113.7;proto=https")
                        .header("X-Forwarded-For", "203.0.113.7")
                        .header("X-Forwarded-Host", "evil.example")
                        .header("X-Forwarded-Proto", "https")
                        .header("X-Extra", "remove")
                        .method(route.method().name(), HttpRequest.BodyPublishers.ofString(requestBody))
                        .build();
                var response = client.send(outgoing, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).isEqualTo("{\"result\":\"unchanged\"}");
                assertThat(other.calls.get()).isEqualTo(otherCalls);
                var cacheControl = response.headers().firstValue("Cache-Control");
                if (target == EXERCISE_CATALOG) {
                    assertThat(cacheControl).isEmpty();
                } else {
                    assertThat(cacheControl).contains("no-store");
                }
                var received = target.received.get();
                assertThat(received.method()).isEqualTo(route.method().name());
                assertThat(received.path()).isEqualTo(path);
                assertThat(received.body()).isEqualTo(requestBody);
                assertThat(received.header("Content-Type")).isEqualTo("application/json");
                assertThat(received.header("Accept")).isEqualTo("application/json");
                assertThat(received.header("Idempotency-Key")).isEqualTo(idempotencyKey);
                if (target != VIDEO_PROOF || path.contains("/playback?")) {
                    assertAbsentHeaders(received, "X-Device-Id", "X-Device-Signature");
                }
                assertAuthorization(received, route.access() == RouteAccess.PUBLIC ? null : "Bearer " + token);
                assertThat(received.header("X-Forwarded-For")).isEqualTo("127.0.0.1");
                assertAbsentHeaders(received, "X-User-Id", "X-Roles", "Cookie", "Forwarded",
                        "X-Forwarded-Host", "X-Forwarded-Proto", "X-Extra");
                String id = response.headers().firstValue("X-Request-Id").orElseThrow();
                assertThat(UUID.fromString(id)).isNotNull();
                assertThat(received.header("X-Request-Id")).isEqualTo(id);
            }
        }
        assertThat(UPSTREAM.calls.get()).isEqualTo(5);
        assertThat(ACCOUNTS.calls.get()).isEqualTo(2);
        assertThat(COINS.calls.get()).isEqualTo(3);
        assertThat(EXERCISE_CATALOG.calls.get()).isEqualTo(1);
        assertThat(CHALLENGE.calls.get()).isEqualTo(7);
        assertThat(VIDEO_PROOF.calls.get()).isEqualTo(15);
        assertThat(MODERATION.calls.get()).isEqualTo(3);
        verify(sessions, times(32)).isActive(ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    @Test
    void inactiveModeratorSessionCannotReadOrDecide() throws Exception {
        Map<String, Object> moderator = claims();
        moderator.put("roles", List.of("MODERATOR"));
        String token = sign(moderator);
        when(sessions.isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any())).thenReturn(false);
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (GatewayRoute route : GatewayRouteCatalog.routes()) {
                if (!route.path().contains("/moderation/") && !route.path().endsWith("/playback")) {
                    continue;
                }
                String path = route.path().replaceAll("\\{[a-zA-Z]+}", UUID.randomUUID().toString());
                if (path.endsWith("/playback")) {
                    path += "?caseId=" + UUID.randomUUID();
                }
                HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Authorization", "Bearer " + token)
                        .method(route.method().name(), HttpRequest.BodyPublishers.noBody()).build();
                assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            }
        }
        verify(sessions, times(4)).isActive(ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any());
        assertThat(MODERATION.calls.get()).isZero();
        assertThat(VIDEO_PROOF.calls.get()).isZero();
    }

    /** Исключает значения заголовков из отчёта об ошибке. */
    private static void assertAbsentHeaders(TestUpstream.Received received, String... names) {
        for (String name : names) {
            assertThat(received.headers().containsKey(name)).as("Unexpected header %s", name).isFalse();
        }
    }

    /** Сравнивает Bearer без вывода токена при несовпадении. */
    private static void assertAuthorization(TestUpstream.Received received, String expected) {
        assertThat(Objects.equals(received.header("Authorization"), expected)).as("Bearer matches").isTrue();
    }

    /** Проверяет каждый путь OpenAPI независимо от каталога маршрутов. */
    @ParameterizedTest
    @CsvSource({
            "GET, /tasks/{taskId}/preparation",
            "POST, /devices/registration-challenges",
            "POST, /devices",
            "POST, /capture-attempts",
            "POST, /capture-attempts/{attemptId}/start",
            "POST, /capture-attempts/{attemptId}/prompts/{promptId}/complete",
            "POST, /capture-attempts/{attemptId}/commitments",
            "POST, /capture-attempts/{attemptId}/final-prompt",
            "POST, /capture-attempts/{attemptId}/finish",
            "POST, /capture-attempts/{attemptId}/abort",
            "GET, /capture-attempts/{attemptId}",
            "POST, /submissions/{submissionId}/upload-urls",
            "POST, /submissions/{submissionId}/confirm-parts",
            "GET, /submissions/{submissionId}"})
    void videoProofRequiresActiveSession(String method, String template) throws Exception {
        boolean forwardsDeadline = template.equals("/tasks/{taskId}/preparation")
                || template.equals("/capture-attempts/{attemptId}/finish");
        AtomicReference<Instant> sessionDeadline = new AtomicReference<>();
        String path = "/api/v1/video-proof" + template.replaceAll("\\{[a-zA-Z]+}", UUID.randomUUID().toString());
        URI uri = URI.create("http://127.0.0.1:" + port + path);
        Map<String, Object> expired = claims();
        expired.put("iat", NOW.minusSeconds(20).getEpochSecond());
        expired.put("exp", NOW.minusSeconds(1).getEpochSecond());
        Map<String, Object> valid = claims();
        String token = sign(valid);
        String user = (String) valid.get("sub");
        String session = (String) valid.get("sid");
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                    .method(method, HttpRequest.BodyPublishers.noBody())
                    .header("X-User-Id", UUID.randomUUID().toString())
                    .header("X-Request-Deadline-Millis", "1")
                    .header("X-Device-Id", "test-device")
                    .header("X-Device-Signature", "test-signature");
            for (String invalid : List.of("", "invalid", sign(valid, key(), "trusted"), sign(expired))) {
                if (!invalid.isEmpty()) {
                    request.setHeader("Authorization", "Bearer " + invalid);
                }
                assertVideoProofError(client, request.build(), 401, "invalid_access_token");
            }
            verifyNoInteractions(sessions);
            when(sessions.isActive(ArgumentMatchers.eq(user), ArgumentMatchers.eq(session), ArgumentMatchers.any(),
                    ArgumentMatchers.any())).thenReturn(false)
                    .thenThrow(new SessionVerificationUnavailableException("offline"))
                    .thenAnswer(invocation -> {
                        RequestDeadline deadline = invocation.getArgument(3);
                        assertThat(deadline.remainingNanos()).isPositive().isLessThanOrEqualTo(7_000_000_000L);
                        if (forwardsDeadline) {
                            sessionDeadline.set(Instant.now().plusNanos(deadline.remainingNanos()));
                            // Имитируем задержку ответа Identity, чтобы отличить остаток от новых семи секунд.
                            TimeUnit.MILLISECONDS.sleep(200);
                        }
                        return true;
                    });
            HttpRequest authorized = request.setHeader("Authorization", "Bearer " + token).build();
            assertVideoProofError(client, authorized, 401, "invalid_access_token");
            assertVideoProofError(client, authorized, 503, "identity_unavailable");
            assertThat(VIDEO_PROOF.calls.get()).isZero();
            HttpResponse<String> response = client.send(authorized, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().allValues("Cache-Control")).containsExactly("no-store");
            assertThat(VIDEO_PROOF.calls.get()).isOne();
            TestUpstream.Received received = VIDEO_PROOF.received.get();
            assertThat(received.path()).isEqualTo(path);
            assertThat(received.method()).isEqualTo(method);
            assertAbsentHeaders(received, "X-User-Id");
            if (forwardsDeadline) {
                long deadline = Long.parseLong(received.header("X-Request-Deadline-Millis"));
                long expected = sessionDeadline.get().toEpochMilli();
                assertThat(deadline).isBetween(expected - 50, expected + 50);
            } else {
                assertAbsentHeaders(received, "X-Request-Deadline-Millis");
            }
            if (!template.startsWith("/submissions/") && !template.equals("/capture-attempts/{attemptId}")) {
                assertAbsentHeaders(received, "X-Device-Id", "X-Device-Signature");
            }
            verify(sessions, times(3)).isActive(ArgumentMatchers.eq(user), ArgumentMatchers.eq(session),
                    ArgumentMatchers.any(), ArgumentMatchers.any());
        }
    }

    /** Проверяет ответ самого Gateway до передачи запроса владельцу. */
    private void assertVideoProofError(HttpClient client, HttpRequest request, int status, String code) throws Exception {
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        if (status == 401) {
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        }
        JsonNode error = mapper.readTree(response.body()).get("error");
        assertThat(error.get("code").asString()).isEqualTo(code);
        assertThat(response.headers().firstValue("X-Request-Id")).contains(error.get("requestId").asString());
    }

    /** Сравнивает полученные байты и заголовки со всеми примерами TVP1, включая пустые GET. */
    @Test
    void preservesVideoProofSignatureVectors() throws Exception {
        Path vectors = Path.of("../../contracts/examples/video-proof-v1/vectors.json");
        String token = sign(claims());
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (JsonNode vector : mapper.readTree(vectors.toFile()).get("vectors")) {
                String path = vector.get("path").asString();
                byte[] body = vector.hasNonNull("rawBody")
                        ? vector.get("rawBody").asString().getBytes(StandardCharsets.UTF_8)
                        : mapper.writeValueAsBytes(vector.get("body"));
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Authorization", "Bearer " + token)
                        .method(vector.get("method").asString(), HttpRequest.BodyPublishers.ofByteArray(body));
                JsonNode headers = vector.get("headers");
                headers.properties().forEach(entry -> request.header(entry.getKey(), entry.getValue().asString()));
                assertThat(client.send(request.build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
                TestUpstream.Received received = VIDEO_PROOF.received.get();
                assertThat(received.path()).isEqualTo(path);
                assertThat(Arrays.equals(received.bytes(), body)).as("TVP1 %s", path).isTrue();
                headers.properties().forEach(entry -> assertThat(entry.getValue().asString()
                        .equals(received.header(entry.getKey()))).as("%s %s", path, entry.getKey()).isTrue());
            }
        }
        assertThat(VIDEO_PROOF.calls.get()).isEqualTo(13);
    }

    /** Проверяет передачу большого JSON без изменения байтов с Content-Length и без него. */
    @ParameterizedTest
    @ValueSource(strings = {"/devices", "/submissions/00000000-0000-0000-0000-000000000001/confirm-parts"})
    void forwardsLargeVideoProofJsonUnchanged(String path) throws Exception {
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof" + path);
        byte[] body = ("{" + " ".repeat(100_000) + "}\n").getBytes(StandardCharsets.UTF_8);
        String token = sign(claims());
        try (HttpClient client = HttpClient.newHttpClient()) {
            for (HttpRequest.BodyPublisher publisher : List.of(
                    HttpRequest.BodyPublishers.ofByteArray(body),
                    HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))) {
                HttpRequest request = HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json").POST(publisher).build();
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(Arrays.equals(VIDEO_PROOF.received.get().bytes(), body)).isTrue();
            }
        }
        assertThat(VIDEO_PROOF.calls.get()).isEqualTo(2);
    }

    /** Сохраняет статус и код владельца даже при совпадении статуса с ошибкой Gateway. */
    @ParameterizedTest
    @CsvSource({"429, registration_rate_limit_exceeded", "503, service_unavailable",
            "503, attestation_unavailable", "401, invalid_access_token"})
    void preservesVideoProofErrorsWithoutRetry(int status, String code) throws Exception {
        VIDEO_PROOF.status.set(status);
        String body = "{\"error\":{\"code\":\"" + code + "\",\"message\":\"owner\"}}";
        VIDEO_PROOF.responseBody.set(body);
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof/devices");
        HttpRequest request = HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + sign(claims()))
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(status);
            assertThat(response.body()).isEqualTo(body);
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
            if (status == 429) {
                assertThat(response.headers().firstValue("Retry-After")).contains("17");
            }
            if (status == 401) {
                assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
            }
            assertThat(VIDEO_PROOF.calls.get()).isOne();
        }
    }

    @ParameterizedTest
    @CsvSource({
            "/api/v1/challenges?limit=20&cursor=00000000-0000-0000-0000-000000000001, false",
            "/api/v1/challenges/me, false",
            "/api/v1/challenges/me/tasks, false",
            "/api/v1/challenges/me?limit=100&cursor=00000000-0000-0000-0000-000000000002, false",
            "/api/v1/challenges?cursor=AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA, false",
            "/api/v1/challenges/me?cursor=AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA, false",
            "/api/v1/challenges/00000000-0000-0000-0000-000000000003, true"})
    void challengeReadsRequireAnActiveSession(String path, boolean forwardsDetailDeadline) throws Exception {
        var claims = claims();
        String user = (String) claims.get("sub");
        String session = (String) claims.get("sid");
        when(sessions.isActive(ArgumentMatchers.eq(user), ArgumentMatchers.eq(session),
                ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenReturn(false)
                .thenThrow(new SessionVerificationUnavailableException("offline"))
                .thenReturn(true);
        String bearer = "Bearer " + sign(claims);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("X-Request-Deadline-Millis", "1")
                .header("Authorization", bearer).GET().build();
        try (var client = HttpClient.newHttpClient()) {
            var inactive = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(inactive.statusCode()).isEqualTo(401);
            assertThat(inactive.body()).contains("invalid_access_token");
            var offline = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(offline.statusCode()).isEqualTo(503);
            assertThat(offline.body()).contains("identity_unavailable");
            assertThat(CHALLENGE.calls.get()).isZero();

            var active = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(active.statusCode()).isEqualTo(200);
            assertThat(CHALLENGE.calls.get()).isOne();
            var received = CHALLENGE.received.get();
            assertThat(received.method()).isEqualTo("GET");
            assertAuthorization(received, bearer);
            URI expected = URI.create(path);
            URI forwarded = URI.create(received.path());
            assertThat(forwarded.getPath()).isEqualTo(expected.getPath());
            if (expected.getQuery() == null) {
                assertThat(forwarded.getQuery()).isNull();
            } else {
                assertThat(forwarded.getQuery().split("&")).containsExactlyInAnyOrder(expected.getQuery().split("&"));
            }
            if (forwardsDetailDeadline) {
                assertThat(Long.parseLong(received.header("X-Request-Deadline-Millis"))).isGreaterThan(1L);
            } else {
                assertThat(received.header("X-Request-Deadline-Millis")).isNull();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "userId=00000000-0000-4000-8000-000000000002",
            "limit=20",
            "cursor=00000000-0000-4000-8000-000000000003"})
    void b14RejectsMyTasksQueryBeforeCallingChallenge(String query) throws Exception {
        var player = claims();
        player.put("sub", "00000000-0000-4000-8000-000000000001");
        var uri = URI.create("http://127.0.0.1:" + port + "/api/v1/challenges/me/tasks?" + query);
        var request = HttpRequest.newBuilder(uri)
                .header("Authorization", "Bearer " + sign(player)).GET().build();
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(400);
            var error = mapper.readTree(response.body()).get("error");
            assertThat(error.get("code").asString()).isEqualTo("invalid_request");
            assertThat(error.get("requestId").asString())
                    .isEqualTo(response.headers().firstValue("X-Request-Id").orElseThrow());
            assertThat(CHALLENGE.calls.get()).isZero();
        }
    }

    @Test
    void joinRequiresAnActiveSessionBeforeCallingChallenge() throws Exception {
        var claims = claims();
        when(sessions.isActive(ArgumentMatchers.eq((String) claims.get("sub")),
                ArgumentMatchers.eq((String) claims.get("sid")),
                ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenReturn(false)
                .thenThrow(new SessionVerificationUnavailableException("offline"))
                .thenReturn(true);
        String path = "/api/v1/challenges/" + UUID.randomUUID() + "/joins";
        String key = UUID.randomUUID().toString();
        String bearer = "Bearer " + sign(claims);
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", bearer).header("Idempotency-Key", key);
        var request = builder.copy().header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        try (var client = HttpClient.newHttpClient()) {
            var inactive = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(inactive.statusCode()).isEqualTo(401);
            var offline = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(offline.statusCode()).isEqualTo(503);
            assertThat(offline.body()).contains("identity_unavailable");
            assertThat(CHALLENGE.calls.get()).isZero();

            assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            assertThat(CHALLENGE.calls.get()).isOne();
            var forwarded = CHALLENGE.received.get();
            assertThat(forwarded.method()).isEqualTo("POST");
            assertThat(forwarded.path()).isEqualTo(path);
            assertThat(forwarded.body()).isEqualTo("{}");
            assertThat(forwarded.header("Idempotency-Key")).isEqualTo(key);
            assertAuthorization(forwarded, bearer);

            var withoutBody = builder.POST(HttpRequest.BodyPublishers.noBody()).build();
            assertThat(client.send(withoutBody, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            assertThat(CHALLENGE.calls.get()).isEqualTo(2);
            assertThat(CHALLENGE.received.get().body()).isEmpty();
            assertThat(CHALLENGE.received.get().header("Idempotency-Key")).isEqualTo(key);
        }
    }

    @Test
    void preservesDownstreamErrorsAndRedirectsWithoutRetriesOrCookieReuse() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (int status : List.of(422, 307, 503)) {
                UPSTREAM.status.set(status);
                int before = UPSTREAM.calls.get();
                var response = request(client, "/api/v1/auth/login", "");
                assertThat(response.statusCode()).isEqualTo(status);
                assertThat(response.body()).isEqualTo("{\"result\":\"unchanged\"}");
                assertThat(UPSTREAM.calls.get()).isEqualTo(before + 1);
                assertThat(UPSTREAM.received.get().header("Cookie")).isNull();
            }
        }
    }

    @Test
    void preservesFormAndMultipartBodiesWithoutTurningThemIntoQueryParameters() throws Exception {
        var bodies = Map.of("application/x-www-form-urlencoded", "name=a%20b&name=c+z&literal=%2f",
                "multipart/form-data; boundary=sample",
                "--sample\r\nContent-Disposition: form-data; name=\"x\"\r\n\r\nvalue\r\n--sample--\r\n");
        try (var client = HttpClient.newHttpClient()) {
            for (var entry : bodies.entrySet()) {
                var outgoing = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                        .header("Content-Type", entry.getKey())
                        .POST(HttpRequest.BodyPublishers.ofString(entry.getValue()))
                        .build();
                assertThat(client.send(outgoing, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
                assertThat(UPSTREAM.received.get().body()).isEqualTo(entry.getValue());
                assertThat(UPSTREAM.received.get().path()).isEqualTo("/api/v1/auth/login");
                assertThat(UPSTREAM.received.get().header("Content-Type")).isEqualTo(entry.getKey());
            }
        }
    }

    @Test
    void forwardsBodyLargerThanOneMegabyteWithoutApplicationLimit() throws Exception {
        String body = "x".repeat(2 * 1024 * 1024);
        try (var client = HttpClient.newHttpClient()) {
            var outgoing = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/auth/login"))
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            assertThat(client.send(outgoing, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
            assertThat(UPSTREAM.received.get().body()).isEqualTo(body);
        }
    }

    @Test
    void accountsRejectsInvalidJwtAndInactiveOrUnavailableSessionWithoutForwarding() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (String method : List.of("GET", "PUT")) {
                assertThat(profileRequest(client, method, "bad").statusCode()).isEqualTo(401);
                verify(sessions, never()).isActive(ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.any(), ArgumentMatchers.any());
                doReturn(false)
                        .when(sessions)
                        .isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                                ArgumentMatchers.any());
                assertThat(profileRequest(client, method, sign(claims())).statusCode()).isEqualTo(401);
                when(sessions.isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                        ArgumentMatchers.any()))
                        .thenThrow(new SessionVerificationUnavailableException("private diagnostics"));
                var failed = profileRequest(client, method, sign(claims()));
                assertThat(failed.statusCode()).isEqualTo(503);
                assertThat(failed.body()).contains("identity_unavailable").doesNotContain("private diagnostics");
                clearInvocations(sessions);
            }
        }
        assertThat(ACCOUNTS.calls.get()).isZero();
        assertThat(UPSTREAM.calls.get()).isZero();
    }

    @Test
    void accountsPreservesResponseStatusAndGeneratedRequestId() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (String method : List.of("GET", "PUT")) {
                for (int status : List.of(200, 400, 409, 422, 503)) {
                    ACCOUNTS.status.set(status);
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/accounts/me"))
                            .header("Authorization", "Bearer " + sign(claims()))
                            .method(method, HttpRequest.BodyPublishers.noBody())
                            .build();
                    int before = ACCOUNTS.calls.get();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    assertThat(response.statusCode()).isEqualTo(status);
                    assertThat(response.body()).isEqualTo("{\"result\":\"unchanged\"}");
                    String id = response.headers().firstValue("X-Request-Id").orElseThrow();
                    assertThat(UUID.fromString(id)).isNotNull();
                    assertThat(ACCOUNTS.received.get().header("X-Request-Id")).isEqualTo(id);
                    assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
                    assertThat(ACCOUNTS.calls.get()).isEqualTo(before + 1);
                }
            }
        }
        assertThat(UPSTREAM.calls.get()).isZero();
    }

    @Test
    void accountsReplacesValidClientRequestIdWithGatewayGeneratedId() throws Exception {
        String id = UUID.randomUUID().toString();
        try (var client = HttpClient.newHttpClient()) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/accounts/me"))
                    .header("Authorization", "Bearer " + sign(claims()))
                    .header("X-Request-Id", id)
                    .GET()
                    .build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            String generated = response.headers().firstValue("X-Request-Id").orElseThrow();
            assertThat(UUID.fromString(generated)).isNotNull();
            assertThat(generated).isNotEqualTo(id);
            assertThat(ACCOUNTS.received.get().header("X-Request-Id")).isEqualTo(generated);
        }
    }

    @Test
    void catalogRejectsInvalidSignatureBeforeCallingSessionOrCatalog() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var outgoing = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/exercise-catalog"))
                .header("Authorization", "Bearer " + sign(claims(), key(), "trusted")).GET().build();
            var response = client.send(outgoing, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("invalid_access_token", response.headers().firstValue("X-Request-Id").orElseThrow());
            assertThat(EXERCISE_CATALOG.calls.get()).isZero();
            verify(sessions, never()).isActive(ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any(), ArgumentMatchers.any());
        }
    }

    @Test
    void coinsRouteRequiresJwtAndSessionAndForwardsBearerAndCanonicalRequestId() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            assertThat(coinsRequest(client, "").statusCode()).isEqualTo(401);
            assertThat(coinsRequest(client, "bad").statusCode()).isEqualTo(401);
            verify(sessions, never()).isActive(ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any(), ArgumentMatchers.any());
            assertThat(COINS.calls.get()).isZero();

            var claims = claims();
            var user = (String) claims.get("sub");
            var session = (String) claims.get("sid");
            when(sessions.isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any())).thenReturn(false);
            var rejected = coinsRequest(client, sign(claims));
            assertThat(rejected.statusCode()).isEqualTo(401);
            assertThat(rejected.body()).contains("invalid_access_token");
            verify(sessions).isActive(ArgumentMatchers.eq(user), ArgumentMatchers.eq(session),
                    ArgumentMatchers.any(), ArgumentMatchers.any());
            assertThat(COINS.calls.get()).isZero();
            clearInvocations(sessions);

            when(sessions.isActive(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.any())).thenReturn(true);
            String token = sign(claims);
            String clientRequestId = UUID.randomUUID().toString();
            var response = coinsRequest(client, token, clientRequestId);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(COINS.calls.get()).isEqualTo(1);
            var received = COINS.received.get();
            assertAuthorization(received, "Bearer " + token);
            String generated = response.headers().firstValue("X-Request-Id").orElseThrow();
            assertThat(UUID.fromString(generated)).isNotNull();
            assertThat(generated).isNotEqualTo(clientRequestId);
            verify(sessions).isActive(ArgumentMatchers.eq(user), ArgumentMatchers.eq(session),
                    ArgumentMatchers.eq(generated), ArgumentMatchers.any());
            assertThat(received.header("X-Request-Id")).isEqualTo(generated);
        }
        assertThat(UPSTREAM.calls.get()).isZero();
        assertThat(ACCOUNTS.calls.get()).isZero();
    }

    @Test
    void coinsPreservesResponseStatusBodyAndGeneratedRequestId() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (int status : List.of(200, 401, 500, 503)) {
                COINS.status.set(status);
                var response = coinsRequest(client, sign(claims()));
                assertThat(response.statusCode()).isEqualTo(status);
                assertThat(response.body()).isEqualTo("{\"result\":\"unchanged\"}");
                assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
                String id = response.headers().firstValue("X-Request-Id").orElseThrow();
                assertThat(UUID.fromString(id)).isNotNull();
                var received = COINS.received.get();
                assertThat(received.method()).isEqualTo("GET");
                assertThat(received.path()).isEqualTo("/api/v1/coins/me");
                assertThat(received.header("X-Request-Id")).isEqualTo(id);
            }
        }
        assertThat(UPSTREAM.calls.get()).isZero();
        assertThat(ACCOUNTS.calls.get()).isZero();
    }

    private HttpResponse<String> coinsRequest(HttpClient client, String token) throws Exception {
        return coinsRequest(client, token, null);
    }

    private HttpResponse<String> coinsRequest(HttpClient client, String token, String clientRequestId) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/coins/me")).GET();
        if (!token.isEmpty()) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (clientRequestId != null) {
            builder.header("X-Request-Id", clientRequestId);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> profileRequest(HttpClient client, String method, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/accounts/me"))
                .header("Authorization", "Bearer " + token)
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> request(HttpClient client, String path, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("X-User-Id", UUID.randomUUID().toString())
                .header("X-Roles", "ADMIN")
                .POST(HttpRequest.BodyPublishers.noBody());
        if (!token.isEmpty()) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
