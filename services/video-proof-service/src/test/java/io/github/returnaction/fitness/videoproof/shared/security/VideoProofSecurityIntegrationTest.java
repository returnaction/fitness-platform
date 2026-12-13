package io.github.returnaction.fitness.videoproof.shared.security;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Проверяет локальную HTTP-границу на настоящем Tomcat без подключения к БД. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
        "spring.liquibase.enabled=false"
})
@ActiveProfiles("test")
@Import(VideoProofSecurityIntegrationTest.Probe.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VideoProofSecurityIntegrationTest {

    private static final String API = "/api/v1/video-proof";
    private static final String PLAYER = UUID.randomUUID().toString();
    private static final String REQUEST_ID = UUID.randomUUID().toString();
    private static final byte[] EMPTY = new byte[0];

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    private HttpClient client;
    private String bearer;

    @BeforeAll
    void openClient() throws Exception {
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        bearer = token(PLAYER);
    }

    @AfterAll
    void closeClient() {
        client.close();
    }

    @Test
    void usesTestConfigurationWithoutPersonalEnvFiles(@Autowired ConfigurableEnvironment environment) {
        List<String> sources = environment.getPropertySources().stream().map(source -> source.getName()).toList();
        assertThat(sources)
                .anyMatch(name -> name.contains("test-environment.properties"))
                .noneMatch(name -> name.contains(".env"));
    }

    @Test
    void testListenerBindsOnlyToLoopback(@Autowired WebServerApplicationContext context) {
        TomcatWebServer server = (TomcatWebServer) context.getWebServer();
        AbstractProtocol<?> protocol = (AbstractProtocol<?>) server.getTomcat().getConnector().getProtocolHandler();
        assertThat(protocol.getLocalPort()).isEqualTo(port);
        assertThat(protocol.getAddress().getHostAddress()).isEqualTo("127.0.0.1");
    }

    @ParameterizedTest
    @CsvSource({
            "GET, /tasks/{id}/preparation",
            "POST, /devices/registration-challenges",
            "POST, /devices",
            "POST, /capture-attempts",
            "POST, /capture-attempts/{id}/start",
            "POST, /capture-attempts/{id}/prompts/{id}/complete",
            "POST, /capture-attempts/{id}/commitments",
            "POST, /capture-attempts/{id}/final-prompt",
            "POST, /capture-attempts/{id}/finish",
            "POST, /capture-attempts/{id}/abort",
            "GET, /capture-attempts/{id}",
            "POST, /submissions/{id}/upload-urls",
            "POST, /submissions/{id}/confirm-parts",
            "GET, /submissions/{id}"
    })
    void onlyBearerSubjectAuthenticatesTheExactOperation(String method, String template) throws Exception {
        String path = API + template.replace("{id}", UUID.randomUUID().toString());
        assertAccepted(send(method, path, EMPTY, false, bearer), EMPTY);
        assertError(send(method, path, EMPTY, false), 401, "invalid_access_token");
        assertError(send(method, path, EMPTY, false, "Bearer invalid"), 401, "invalid_access_token");
        assertError(send(method, path + "?userId=" + PLAYER, EMPTY, false, bearer), 400, "invalid_request");
        String wrongMethod = method.equals("GET") ? "POST" : "GET";
        assertError(send(wrongMethod, path, EMPTY, false, bearer), 403, "forbidden");
    }

    @Test
    void mvcAndFilterUseTheSameErrorResponse() throws Exception {
        HttpResponse<byte[]> mvc = send("GET", API + "/tasks/invalid-uuid/preparation", EMPTY, false, bearer);
        HttpResponse<byte[]> filterResponse = send("GET", API + "/tasks/" + UUID.randomUUID() + "/preparation?extra=1",
            EMPTY, false, bearer);
        assertError(mvc, 400, "invalid_request");
        assertError(filterResponse, 400, "invalid_request");
        assertThat(mvc.body()).isEqualTo(filterResponse.body());
    }

    @Test
    void checksAccessBeforeReadingAnOversizedBody() throws Exception {
        byte[] body = new byte[16_385];
        assertError(send("POST", API + "/capture-attempts", body, false), 401, "invalid_access_token");
        assertError(send("POST", API + "/unknown", body, false, bearer), 403, "forbidden");
        assertError(send("POST", API + "/capture-attempts", body, false, bearer), 413, "request_too_large");
    }

    @Test
    void checksAccessAndSizeBeforeQueryParameters() throws Exception {
        String path = API + "/capture-attempts?extra=1";
        byte[] oversized = new byte[16_385];
        assertError(send("POST", path, oversized, true), 401, "invalid_access_token");
        assertError(send("POST", path, oversized, true, bearer), 413, "request_too_large");
        assertError(send("POST", path, EMPTY, true, bearer), 400, "invalid_request");
    }

    @Test
    void deniesUnknownPathsAndAmbiguousOrNonCanonicalSubjects() throws Exception {
        assertError(send("POST", API + "/unknown", EMPTY, false, bearer), 403, "forbidden");
        assertError(send("GET", "/actuator/env", EMPTY, false), 403, "forbidden");
        assertError(send("POST", API + "/devices", EMPTY, false, bearer + ", " + bearer), 401, "invalid_access_token");
        assertError(send("POST", API + "/devices", EMPTY, false, bearer, bearer), 401, "invalid_access_token");
        assertError(send("POST", API + "/devices", EMPTY, false, token("1-2-3-4-5")), 401, "invalid_access_token");
        assertError(send("POST", API + "/devices", EMPTY, false, token(null)), 401, "invalid_access_token");
    }

    @ParameterizedTest
    @CsvSource({
            "POST, /devices, 65536",
            "POST, /devices/registration-challenges, 16384",
            "POST, /submissions/{id}/confirm-parts, 16384",
            "GET, /capture-attempts/{id}, 16384"
    })
    void enforcesInclusiveByteLimitWithAndWithoutLength(String method, String template, int limit) throws Exception {
        String path = API + template.replace("{id}", UUID.randomUUID().toString());
        String json = "{ \"note\" : \"Я\" }";
        String padded = json + " ".repeat(limit - json.getBytes(UTF_8).length);
        byte[] exact = padded.getBytes(UTF_8);
        byte[] oversized = (padded + " ").getBytes(UTF_8);
        for (boolean chunked : new boolean[]{true, false}) {
            HttpResponse<byte[]> accepted = send(method, path, exact, chunked, bearer);
            assertAccepted(accepted, exact);
            assertThat(accepted.headers().firstValue("X-Test-Chunked")).contains(Boolean.toString(chunked));
            assertError(send(method, path, oversized, chunked, bearer), 413, "request_too_large");
        }
    }

    @Test
    void passesTheFourRawSignatureVectorsToMvcUnchanged() throws Exception {
        Path vectors = Path.of("../../contracts/examples/video-proof-v1/vectors.json");
        int checked = 0;
        for (JsonNode vector : objectMapper.readTree(vectors.toFile()).get("vectors")) {
            if (vector.get("operation").asInt() < 11) {
                continue;
            }
            String method = vector.get("method").asString();
            byte[] body = vector.get("rawBody").asString().getBytes(UTF_8);
            if (method.equals("GET")) {
                assertThat(body).isEmpty();
            }
            assertAccepted(send(method, vector.get("path").asString(), body, true, bearer), body);
            checked++;
        }
        assertThat(checked).isEqualTo(4);
    }

    /** Запрос с подставленными пользовательскими и служебными заголовками. */
    private HttpResponse<byte[]> send(String method, String path, byte[] body, boolean chunked,
                                      String... credentials) throws Exception {
        HttpRequest.BodyPublisher publisher = chunked
                ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))
                : HttpRequest.BodyPublishers.ofByteArray(body);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .method(method, publisher)
                .header("Content-Type", "application/json")
                .header("X-Request-Id", REQUEST_ID)
                .header("X-User-Id", UUID.randomUUID().toString())
                .header("X-Roles", "ADMIN")
                .header("X-Forwarded-For", "192.0.2.1");
        for (String credential : credentials) {
            request.header("Authorization", credential);
        }
        HttpResponse<byte[]> response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.headers().firstValue("X-Request-Id")).contains(REQUEST_ID);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
        return response;
    }

    /** Подпись тестового ключа служит для формата JWT. Доверенный ключ и срок проверяет Gateway. */
    private String token(String subject) throws Exception {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader(JWSAlgorithm.ES256),
                new JWTClaimsSet.Builder().subject(subject).build());
        jwt.sign(new ECDSASigner(new ECKeyGenerator(Curve.P_256).generate()));
        return "Bearer " + jwt.serialize();
    }

    /** Сверяет отпечаток, не выводя тело запроса при несовпадении. */
    private void assertAccepted(HttpResponse<byte[]> response, byte[] body) throws Exception {
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Test-Principal")).contains(PLAYER);
        assertThat(response.body()).isEqualTo(MessageDigest.getInstance("SHA-256").digest(body));
    }

    /** Сверяет статус, формат и связь ошибки с исходным запросом. */
    private void assertError(HttpResponse<byte[]> response, int status, String code) {
        assertThat(response.statusCode()).isEqualTo(status);
        if (status == 401) {
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        }
        JsonNode error = objectMapper.readTree(response.body()).get("error");
        assertThat(error.get("code").asString()).isEqualTo(code);
        assertThat(error.get("message").asString()).isNotBlank();
        assertThat(error.get("details").isArray()).isTrue();
        assertThat(error.get("details").size()).isZero();
        assertThat(error.get("requestId").asString()).isEqualTo(REQUEST_ID);
    }

    /** Только в тестах принимает также неверные методы и путь, чтобы отказ проверял именно Security. */
    @TestComponent
    @RestController
    @RequestMapping(API)
    static class Probe {

        /** Возвращает результаты наблюдения в MVC без данных авторизации и исходного JSON. */
        @RequestMapping({"/tasks/{id}/preparation", "/devices/registration-challenges", "/devices",
                "/capture-attempts", "/capture-attempts/{id}/start", "/capture-attempts/{id}/prompts/{prompt}/complete",
                "/capture-attempts/{id}/commitments", "/capture-attempts/{id}/final-prompt",
                "/capture-attempts/{id}/finish", "/capture-attempts/{id}/abort", "/capture-attempts/{id}",
                "/submissions/{id}/upload-urls", "/submissions/{id}/confirm-parts", "/submissions/{id}", "/unknown"})
        ResponseEntity<byte[]> inspect(@AuthenticationPrincipal UUID player, Authentication authentication,
                                       @PathVariable(name = "id", required = false) UUID id,
                                       @RequestBody(required = false) byte[] body, HttpServletRequest request)
                throws Exception {
            assertThat(authentication.getAuthorities()).isEmpty();
            assertThat(request.getSession(false)).isNull();
            return ResponseEntity.ok()
                    .header("X-Test-Principal", player.toString())
                    .header("X-Test-Chunked", Boolean.toString(request.getHeader("Content-Length") == null))
                    .body(MessageDigest.getInstance("SHA-256").digest(body == null ? EMPTY : body));
        }
    }
}
