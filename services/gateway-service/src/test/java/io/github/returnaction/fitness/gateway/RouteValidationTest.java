package io.github.returnaction.fitness.gateway;

import io.github.returnaction.fitness.gateway.routing.RouteValidationFilter;
import io.github.returnaction.fitness.gateway.routing.RouteAccess;
import io.github.returnaction.fitness.gateway.security.session.SessionVerificationClient;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import io.github.returnaction.fitness.gateway.configuration.properties.UpstreamProperties;
import io.github.returnaction.fitness.gateway.routing.GatewayRoute;
import io.github.returnaction.fitness.gateway.routing.GatewayRouteCatalog;
import io.github.returnaction.fitness.gateway.routing.GatewayRouteValidator;
import io.github.returnaction.fitness.gateway.routing.RouteAccessPolicy;
import io.github.returnaction.fitness.gateway.routing.UpstreamId;
import io.github.returnaction.fitness.gateway.security.jwks.JwksInitializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;

/**
 * Проверяет валидацию маршрутов и policy доступа Gateway.
 *
 * <p>Spec 017 T003.3: ожидания каталога расширены для
 * {@code GET /api/v1/coins/me}.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RouteValidationTest {

    @MockitoBean
    private SessionVerificationClient sessions;

    @MockitoBean
    private JwksInitializer jwks;
    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private RouteAccessPolicy policy;
    @Autowired
    private ServletContext servletContext;

    @BeforeEach
    void ready() {
        Mockito.when(jwks.ready()).thenReturn(true);
    }

    @Test
    void rejectsPathThenMethodThenQueryRegardlessOfBearer() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (String bearer : List.of("", "Bearer invalid", "Bearer expired-token")) {
                assertError(client, "POST", "/unknown?x=1", bearer, 404, "not_found");
                assertError(client, "OPTIONS", "/unknown", bearer, 404, "not_found");
                assertError(client, "POST", "/api/v1/video-proof/upload", bearer, 404, "not_found");
                assertError(client, "PUT", "/api/v1/video-proof/devices", bearer, 405, "method_not_allowed");
                assertError(client, "GET", "/api/v1/challenges?limit=1&limit=2", bearer, 400, "invalid_request");
                assertError(client, "POST", "/api/v1/challenges?limit=1", bearer, 400, "invalid_request");
                for (var route : GatewayRouteCatalog.routes()) {
                    String unsupportedMethod = switch (route.path()) {
                        case "/api/v1/accounts/me" -> "POST";
                        case "/api/v1/challenges", "/api/v1/challenges/{challengeId}" -> "DELETE";
                        default -> route.method().name().equals("GET") ? "POST" : "GET";
                    };
                    assertError(client, unsupportedMethod, examplePath(route) + "?x=1", bearer, 405, "method_not_allowed");
                    assertError(client, "OPTIONS", examplePath(route), bearer, 405, "method_not_allowed");
                    assertError(client, "HEAD", examplePath(route), bearer, 405, null);
                    assertError(client, route.method().name(), examplePath(route) + "?x=1", bearer, 400, "invalid_request");
                }
            }
        }
    }

    @Test
    void rejectsInvalidPaginationForBothChallengeLists() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (String path : List.of("/api/v1/challenges", "/api/v1/challenges/me")) {
                for (String query : List.of("limit=", "limit=0", "limit=19", "limit=101", "limit=two", "limit=1&limit=2",
                        "cursor=", "cursor=invalid", "cursor=1-1-1-1-1", "userId=1",
                        "cursor=00000000-0000-0000-0000-000000000001&cursor=00000000-0000-0000-0000-000000000002")) {
                    assertError(client, "GET", path + "?" + query, "", 400, "invalid_request");
                }
            }
        }
    }

    @Test
    void rejectsEmptyQuerySentWithoutClientUriNormalization() throws Exception {
        for (var route : GatewayRouteCatalog.routes()) {
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(3000);
                socket.getOutputStream()
                        .write((route.method().name() + " " + examplePath(route) + "? HTTP/1.1\r\n"
                                + "Host: localhost\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().flush();
                String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertThat(response).startsWith("HTTP/1.1 400").contains("invalid_request");
            }
        }
    }

    @Autowired
    private RouteValidationFilter validation;

    @Test
    void rejectedRequestsNeverInvokeNextFilter() throws Exception {
        for (var request : List.of(new MockHttpServletRequest("POST", "/unknown"),
                new MockHttpServletRequest("GET", "/api/v1/auth/login"),
                new MockHttpServletRequest("POST", "/api/v1/auth/login"))) {
            request.setQueryString("token=untrusted");
            var chain = Mockito.mock(FilterChain.class);
            validation.doFilter(request, new MockHttpServletResponse(), chain);
            Mockito.verifyNoInteractions(chain);
        }
    }

    @Test
    void clearsSelectedRouteOnFailure() {
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        assertThatThrownBy(() -> validation.doFilter(request, new MockHttpServletResponse(), (input, output) -> {
            assertThat(policy.publicRequests().matches(request)).isTrue();
            throw new IllegalStateException("test failure");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(policy.currentRoute(request)).isNull();
        assertThat(policy.publicRequests().matches(request)).isFalse();
        assertThat(policy.protectedRequests().matches(request)).isFalse();
    }

    @Test
    void policyMatchesOnlyCatalogOperationsAndProtectedRouteStaysClosed() throws Exception {
        assertThat(GatewayRouteCatalog.routes()).hasSize(32);
        try (var client = HttpClient.newHttpClient()) {
            for (var route : GatewayRouteCatalog.routes()) {
                var request = new MockHttpServletRequest(route.method().name(), examplePath(route));
                boolean protectedRoute = route.access() == RouteAccess.AUTHENTICATED;
                var invoked = new AtomicBoolean();
                validation.doFilter(request, new MockHttpServletResponse(), (incoming, outgoing) -> {
                    invoked.set(true);
                    assertThat(policy.currentRoute(request)).isSameAs(route);
                    assertThat(policy.protectedRequests().matches(request)).isEqualTo(protectedRoute);
                    assertThat(policy.publicRequests().matches(request)).isEqualTo(!protectedRoute);
                });
                assertThat(invoked).isTrue();
                assertThat(policy.currentRoute(request)).isNull();
                if (protectedRoute) {
                    assertError(client, route.method().name(), examplePath(route), "", 401, "invalid_access_token");
                }
            }
        }
        assertThat(policy.publicRequests().matches(new MockHttpServletRequest("GET", "/api/v1/auth/login"))).isFalse();
        assertThat(servletContext.getFilterRegistrations()
                .values()
                .stream()
                .filter(registration -> registration.getClassName().endsWith(".RouteValidationFilter"))
                .count()).isZero();
    }

    @Test
    void catalogValidationRejectsEmptyDuplicateAndMissingUpstream() {
        var upstreams = new UpstreamProperties(
                Map.of(UpstreamId.IDENTITY, new UpstreamProperties.Settings(URI.create("http://localhost:1")),
                        UpstreamId.ACCOUNT, new UpstreamProperties.Settings(URI.create("http://localhost:2")),
                        UpstreamId.COINS, new UpstreamProperties.Settings(URI.create("http://localhost:3")),
                        UpstreamId.CHALLENGE, new UpstreamProperties.Settings(URI.create("http://localhost:5")),
                        UpstreamId.VIDEO_PROOF, new UpstreamProperties.Settings(URI.create("http://localhost:6")),
                        UpstreamId.EXERCISE_CATALOG, new UpstreamProperties.Settings(URI.create("http://localhost:4"))));
        var routes = GatewayRouteCatalog.routes();
        GatewayRouteValidator.validate(routes, upstreams);
        var missingAccountUpstreams = new UpstreamProperties(Map.of(UpstreamId.IDENTITY,
                new UpstreamProperties.Settings(URI.create("http://localhost:1"))));
        assertThatThrownBy(() -> GatewayRouteValidator.validate(routes, missingAccountUpstreams))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ACCOUNT");
        var emptyRoutes = List.<GatewayRoute>of();
        assertThatThrownBy(() -> GatewayRouteValidator.validate(emptyRoutes, upstreams))
                .isInstanceOf(IllegalStateException.class);
        var duplicatedRoutes = List.of(routes.getFirst(), routes.getFirst());
        assertThatThrownBy(() -> GatewayRouteValidator.validate(duplicatedRoutes, upstreams))
                .isInstanceOf(IllegalStateException.class);
        var emptyUpstreams = new UpstreamProperties(Map.of());
        assertThatThrownBy(() -> GatewayRouteValidator.validate(routes, emptyUpstreams))
                .isInstanceOf(IllegalStateException.class);
    }

    private String examplePath(GatewayRoute route) {
        String id = "00000000-0000-0000-0000-000000000001";
        return route.path().replaceAll("\\{[a-zA-Z]+}", id);
    }

    private void assertError(HttpClient client, String method, String path, String bearer, int status,
        String code) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Origin", "https://untrusted.example")
                .header("X-Request-Id", "client-id")
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (!bearer.isEmpty()) {
            builder.header("Authorization", bearer);
        }
        var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(method + " " + path).isEqualTo(status);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
        assertThat(response.headers().firstValue("Access-Control-Allow-Methods")).isEmpty();
        if (status == 405) {
            String expected = path.startsWith("/api/v1/accounts/me") ? "GET, PUT"
                    : path.split("\\?", 2)[0].equals("/api/v1/challenges") ? "GET, POST"
                    : path.startsWith("/api/v1/coins/me")
                    || path.split("\\?", 2)[0].matches("/api/v1/video-proof/(tasks/[^/]+/preparation|capture-attempts/[^/]+|submissions/[^/]+)")
                    || path.startsWith("/api/v1/coins/daily-reward/status")
                    || path.startsWith("/api/v1/challenge-operations/")
                    || path.split("\\?", 2)[0].equals("/api/v1/challenges/me/tasks")
                    || path.split("\\?", 2)[0].matches("/api/v1/challenges/[^/]+")
                    || path.startsWith("/api/v1/exercise-catalog") ? "GET" : "POST";
            assertThat(response.headers().firstValue("Allow")).contains(expected);
        }
        String id = response.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(UUID.fromString(id)).isNotNull();
        if (code != null) {
            var error = mapper.readTree(response.body()).get("error");
            assertThat(error.get("code").asString()).isEqualTo(code);
            assertThat(error.get("requestId").asString()).isEqualTo(id);
        }
    }
}
