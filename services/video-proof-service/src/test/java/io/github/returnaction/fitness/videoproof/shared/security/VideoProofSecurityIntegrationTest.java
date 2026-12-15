package io.github.returnaction.fitness.videoproof.shared.security;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.protobuf.Timestamp;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision;
import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceRequest;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.repository.TrustedCaptureDeviceRepository;
import io.github.returnaction.fitness.videoproof.device.service.DeviceRegistrationService;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeResult;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeService;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import io.github.returnaction.fitness.videoproof.capture.repository.CaptureCommitmentRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.CapturePromptRepository;
import io.github.returnaction.fitness.videoproof.capture.repository.VideoCaptureAttemptRepository;
import io.github.returnaction.fitness.videoproof.preparation.repository.TaskPreparationRepository;
import io.github.returnaction.fitness.videoproof.submission.repository.VideoSubmissionRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.ConfirmationRepository;
import io.github.returnaction.fitness.videoproof.upload.repository.UploadUrlRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.apache.coyote.AbstractProtocol;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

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
    private static final String DEVICES = API + "/devices";
    private static final String REGISTRATION_CHALLENGES = API + "/devices/registration-challenges";
    private static final String PLAYER = UUID.randomUUID().toString();
    private static final String REQUEST_ID = UUID.randomUUID().toString();
    private static final byte[] EMPTY = new byte[0];

    @MockitoBean
    private TaskPreparationRepository taskPreparationRepo;
    @MockitoBean
    private VideoCaptureAttemptRepository attempts;
    @MockitoBean
    private CapturePromptRepository prompts;
    @MockitoBean
    private CaptureCommitmentRepository commitments;
    @MockitoBean
    private VideoSubmissionRepository submissions;
    @MockitoBean
    private UploadUrlRepository uploadUrls;
    @MockitoBean
    private ConfirmationRepository confirmations;
    @MockitoBean
    private ChallengeAccessClient challengeAccessClient;
    @MockitoBean
    private DeviceRegistrationService deviceRegistrationService;
    @MockitoBean
    private RegistrationChallengeService registrationChallengeService;
    @MockitoBean
    private DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    @MockitoBean
    private TrustedCaptureDeviceRepository trustedCaptureDeviceRepo;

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
            "GET, /submissions/{id}"
    })
    void onlyBearerSubjectAuthenticatesTheExactOperation(String method, String template) throws Exception {
        String path = API + template.replace("{id}", UUID.randomUUID().toString());
        assertAccepted(send(method, path, EMPTY, false, bearer), EMPTY);
        assertError(send(method, path, EMPTY, false), 401, "invalid_access_token");
        assertError(send(method, path, EMPTY, false, "Bearer invalid"), 401, "invalid_access_token");
        String wrongMethod = method.equals("GET") ? "POST" : "GET";
        assertError(send(wrongMethod, path, EMPTY, false, bearer), 403, "forbidden");
    }

    @ParameterizedTest
    @CsvSource({
            "POST, /capture-attempts",
            "POST, /capture-attempts/{id}/start",
            "POST, /capture-attempts/{id}/commitments",
            "POST, /capture-attempts/{id}/final-prompt",
            "POST, /capture-attempts/{id}/finish",
            "POST, /submissions/{id}/upload-urls",
            "POST, /submissions/{id}/confirm-parts",
            "POST, /capture-attempts/{id}/prompts/{id}/complete",
            "POST, /capture-attempts/{id}/abort",
            "GET, /capture-attempts/{id}"
    })
    void captureRequiresAuthenticationBeforeValidation(String method, String template) throws Exception {
        String path = API + template.replace("{id}", UUID.randomUUID().toString());
        assertError(send(method, path, EMPTY, false, bearer), 400, "invalid_request");
        assertError(send(method, path, EMPTY, false), 401, "invalid_access_token");
        assertError(send(method, path, EMPTY, false, "Bearer invalid"), 401, "invalid_access_token");
        assertError(send(method.equals("GET") ? "POST" : "GET", path, EMPTY, false, bearer), 403, "forbidden");
    }

    @Test
    void registrationRequiresAuthenticationAndValidKey() throws Exception {
        assertError(send("POST", REGISTRATION_CHALLENGES, EMPTY, false), 401, "invalid_access_token");
        assertError(send("POST", REGISTRATION_CHALLENGES, EMPTY, false, "Bearer invalid"), 401, "invalid_access_token");
        assertError(send("GET", REGISTRATION_CHALLENGES, EMPTY, false, bearer), 403, "forbidden");
        assertError(send("POST", REGISTRATION_CHALLENGES, EMPTY, false, bearer), 400, "invalid_request");
        assertError(issue("invalid-uuid"), 400, "invalid_request");
        verifyNoInteractions(registrationChallengeService, deviceRegistrationService, challengeAccessClient);
    }

    /** Проверяет настоящий маршрут вместо Probe и подставленный X-User-Id из request(). */
    @Test
    void onlyBearerSubjectAuthenticatesRegisterDevice() throws Exception {
        ObjectNode body = registrationBody();
        byte[] json = objectMapper.writeValueAsBytes(body);
        assertError(send("POST", DEVICES, json, false), 401, "invalid_access_token");
        assertError(send("POST", DEVICES, json, false, "Bearer invalid"), 401, "invalid_access_token");
        assertError(send("GET", DEVICES, EMPTY, false, bearer), 403, "forbidden");
        assertError(send(request(DEVICES).header("Authorization", bearer).setHeader("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json))), 400, "invalid_request");
        verifyNoInteractions(deviceRegistrationService);

        UUID challengeId = UUID.fromString(body.get("registrationChallengeId").asString());
        RegisterDeviceRequest request = new RegisterDeviceRequest(challengeId,
                List.of(body.get("certificateChain").get(0).asString()), body.get("signature").asString());
        when(deviceRegistrationService.registerDevice(UUID.fromString(PLAYER), request))
                .thenThrow(new RegistrationChallengeNotFoundException());
        assertError(send("POST", DEVICES, json, false, bearer), 404, "registration_challenge_not_found");
        verify(deviceRegistrationService).registerDevice(UUID.fromString(PLAYER), request);
    }

    /** Меняет одно поле операции 3. До сервиса и проверки сертификатов запрос дойти не должен. */
    @ParameterizedTest
    @ValueSource(strings = {"userId", "unknown", "missingId", "shortId", "invalidId", "base64Id", "paddedId",
            "missingChain", "emptyChain", "longChain", "nullItem", "emptyItem", "numericItem",
            "missingSignature", "emptySignature", "booleanSignature"})
    @ExtendWith(OutputCaptureExtension.class)
    void rejectsMalformedRegistrationBeforeService(String change, CapturedOutput output) throws Exception {
        ObjectNode body = registrationBody();
        String certificate = body.get("certificateChain").get(0).asString();
        String signature = body.get("signature").asString();
        String id = "registrationChallengeId";
        String chain = "certificateChain";
        switch (change) {
            case "userId", "unknown" -> body.put(change, UUID.randomUUID().toString());
            case "missingId" -> body.remove(id);
            case "shortId" -> body.put(id, "1-2-3-4-5");
            case "invalidId" -> body.put(id, "00000001-0002-0003-0004-00000000000z");
            case "base64Id" -> body.put(id, "AAAAAAAAAAAAAAAAAAAAAA");
            case "paddedId" -> body.put(id, " " + body.get(id).asString());
            case "missingChain" -> body.remove(chain);
            case "emptyChain" -> body.putArray(chain);
            case "longChain" -> body.putPOJO(chain, Collections.nCopies(11, certificate));
            case "nullItem" -> body.putArray(chain).addNull();
            case "emptyItem" -> body.putArray(chain).add("");
            case "numericItem" -> body.putArray(chain).add(1234);
            case "missingSignature" -> body.remove("signature");
            case "emptySignature" -> body.put("signature", "");
            case "booleanSignature" -> body.put("signature", true);
            default -> throw new AssertionError(change);
        }
        HttpResponse<byte[]> response = send("POST", DEVICES, objectMapper.writeValueAsBytes(body), false, bearer);
        assertError(response, 400, "invalid_request");
        verifyNoInteractions(registrationChallengeService, deviceRegistrationService, challengeAccessClient);
        assertThat(new String(response.body(), UTF_8)).doesNotContain(certificate, signature);
        assertThat(output.getAll()).doesNotContain(certificate, signature, bearer.substring("Bearer ".length()));
    }

    @Test
    void rejectsTruncatedDeviceJson() throws Exception {
        String json = objectMapper.writeValueAsString(registrationBody());
        byte[] truncated = json.substring(0, json.length() - 1).getBytes(UTF_8);
        assertError(send("POST", DEVICES, truncated, false, bearer), 400, "invalid_request");
        verifyNoInteractions(deviceRegistrationService);
    }

    /** Синтетический вектор подходит для проверки формата HTTP до криптографии. */
    private ObjectNode registrationBody() {
        Path vectors = Path.of("../../contracts/examples/video-proof-v1/vectors.json");
        return (ObjectNode) objectMapper.readTree(vectors.toFile()).get("vectors").get(0).get("body");
    }

    /** Проверяет прежний ключ после 503, подставленный X-User-Id и безопасный вывод. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void registrationUsesBearerSubjectAndReturnsOnlyTheChallengeFields(CapturedOutput output) throws Exception {
        UUID key = UUID.randomUUID();
        RegistrationChallengeResponse challenge = new RegistrationChallengeResponse(UUID.randomUUID(),
                "u8T3kL9mR2wQ7xN4pZ6vH1sD5aF0jB8cE3gY7nK2qWs", Instant.parse("2026-12-14T19:05:00Z"));
        when(registrationChallengeService.issue(UUID.fromString(PLAYER), key))
                .thenThrow(new CannotCreateTransactionException("test-database-unavailable"))
                .thenReturn(new RegistrationChallengeResult(challenge, true))
                .thenReturn(new RegistrationChallengeResult(challenge, false));

        assertError(issue(key.toString()), 503, "service_unavailable");
        HttpResponse<byte[]> created = issue(key.toString());
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("Cache-Control")).contains("no-store");
        JsonNode body = objectMapper.readTree(created.body());
        assertThat(body.size()).isEqualTo(3);
        assertThat(body.get("registrationChallengeId").asString()).isEqualTo(challenge.registrationChallengeId().toString());
        assertThat(body.get("challenge").asString()).isEqualTo(challenge.challenge());
        assertThat(body.get("expiresAt").asString()).isEqualTo(challenge.expiresAt().toString());

        HttpResponse<byte[]> replay = issue(key.toString());
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(replay.body()).isEqualTo(created.body());
        verifyNoInteractions(challengeAccessClient);
        assertThat(challenge.toString()).doesNotContain(challenge.registrationChallengeId().toString(),
                challenge.challenge(), challenge.expiresAt().toString());
        assertThat(output.getAll()).doesNotContain(bearer.substring("Bearer ".length()), key.toString(),
                challenge.registrationChallengeId().toString(), challenge.challenge(), "test-database-unavailable");
    }

    @Test
    void registrationReportsConsumedExpiredAndThrottledRequests() throws Exception {
        UUID playerId = UUID.fromString(PLAYER);
        UUID consumed = UUID.randomUUID();
        UUID expired = UUID.randomUUID();
        UUID limited = UUID.randomUUID();
        when(registrationChallengeService.issue(playerId, consumed))
                .thenThrow(new RegistrationChallengeConsumedException());
        when(registrationChallengeService.issue(playerId, expired))
                .thenThrow(new RegistrationChallengeExpiredException());
        when(registrationChallengeService.issue(playerId, limited))
                .thenThrow(new RegistrationRateLimitExceededException(Duration.ofSeconds(57)));
        assertError(issue(consumed.toString()), 409, "registration_challenge_consumed");
        assertError(issue(expired.toString()), 410, "registration_challenge_expired");
        HttpResponse<byte[]> response = issue(limited.toString());
        assertError(response, 429, "registration_rate_limit_exceeded");
        assertThat(response.headers().allValues("Retry-After")).containsExactly("57");
    }

    /** Проверяет настоящий контроллер с подставленным X-User-Id и лимитом тестового окружения. */
    @Test
    void preparationUsesBearerSubjectAndConfiguredDuration() throws Exception {
        UUID playerId = UUID.fromString(PLAYER);
        UUID taskId = UUID.randomUUID();
        String path = API + "/tasks/" + taskId + "/preparation";
        when(challengeAccessClient.checkTaskAccess(playerId, taskId, null)).thenReturn(
                CheckTaskAccessResponse.newBuilder()
                        .setDecision(TaskAccessDecision.ALLOWED)
                        .setChallengeId(UUID.randomUUID().toString())
                        .setServerTime(Timestamp.newBuilder().setSeconds(1))
                        .setDeadlineAt(Timestamp.newBuilder().setSeconds(301))
                        .build());

        assertError(send("GET", path, EMPTY, false), 401, "invalid_access_token");
        assertError(send("GET", path, EMPTY, false, "Bearer invalid"), 401, "invalid_access_token");
        assertError(send("POST", path, EMPTY, false, bearer), 403, "forbidden");
        HttpResponse<byte[]> response = send("GET", path, EMPTY, false, bearer);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(response.body()).get("maxDurationSeconds").asInt()).isEqualTo(600);
        verify(taskPreparationRepo).findBlockingAttempt(playerId, taskId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid-uuid", "00000001-0002-0003-0004-00000000000z"})
    void rejectsMalformedTaskId(String taskId) throws Exception {
        assertError(send("GET", API + "/tasks/" + taskId + "/preparation", EMPTY, false, bearer), 400, "invalid_request");
        verifyNoInteractions(taskPreparationRepo, challengeAccessClient);
    }

    /** MVC приводит сокращённый UUID к полному виду. Проверка доступа к заданию сохраняется. */
    @Test
    void checksAccessForNormalizedTaskId() throws Exception {
        UUID playerId = UUID.fromString(PLAYER);
        UUID taskId = UUID.fromString("00000001-0002-0003-0004-000000000005");
        when(challengeAccessClient.checkTaskAccess(playerId, taskId, null)).thenReturn(
                CheckTaskAccessResponse.newBuilder().setDecision(TaskAccessDecision.UNAVAILABLE)
                        .setServerTime(Timestamp.newBuilder().setSeconds(1)).build());

        assertError(send("GET", API + "/tasks/1-2-3-4-5/preparation", EMPTY, false, bearer), 409, "task_unavailable");
        verify(taskPreparationRepo).findBlockingAttempt(playerId, taskId);
        verify(challengeAccessClient).checkTaskAccess(playerId, taskId, null);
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

    @Test
    void passesStatusSignatureVectorToMvcUnchanged() throws Exception {
        Path vectors = Path.of("../../contracts/examples/video-proof-v1/vectors.json");
        int checked = 0;
        for (JsonNode vector : objectMapper.readTree(vectors.toFile()).get("vectors")) {
            if (vector.get("operation").asInt() != 14) {
                continue;
            }
            String method = vector.get("method").asString();
            byte[] body = vector.get("rawBody").asString().getBytes(UTF_8);
            assertThat(method).isEqualTo("GET");
            assertThat(body).isEmpty();
            String path = vector.get("path").asString();
            assertAccepted(send(method, path, body, false, bearer), body);
            assertAccepted(send(method, path, body, true, bearer), body);
            checked++;
        }
        assertThat(checked).isOne();
    }

    private HttpResponse<byte[]> issue(String key) throws Exception {
        return send(request(REGISTRATION_CHALLENGES)
                .POST(HttpRequest.BodyPublishers.noBody())
                .header("Authorization", bearer)
                .header("Idempotency-Key", key));
    }

    private HttpResponse<byte[]> send(String method, String path, byte[] body, boolean chunked,
                                      String... credentials) throws Exception {
        HttpRequest.BodyPublisher publisher = chunked
                ? HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))
                : HttpRequest.BodyPublishers.ofByteArray(body);
        HttpRequest.Builder request = request(path).method(method, publisher);
        for (String credential : credentials) {
            request.header("Authorization", credential);
        }
        return send(request);
    }

    /** Запрос с подставленными пользовательскими и служебными заголовками. */
    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .header("X-Request-Id", REQUEST_ID)
                .header("X-User-Id", UUID.randomUUID().toString())
                .header("X-Roles", "ADMIN")
                .header("X-Forwarded-For", "192.0.2.1");
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request) throws Exception {
        HttpResponse<byte[]> response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.headers().firstValue("X-Request-Id")).contains(REQUEST_ID);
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
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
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
        @RequestMapping({"/submissions/{id}", "/unknown"})
        ResponseEntity<byte[]> inspect(@AuthenticationPrincipal UUID player, Authentication authentication,
                                       @PathVariable(name = "id", required = false) UUID id,
                                       @RequestBody(required = false) byte[] body, HttpServletRequest request)
                throws Exception {
            assertThat(authentication.getAuthorities()).isEmpty();
            assertThat(request.getSession(false)).isNull();
            return ResponseEntity.ok()
                    .header("X-Test-Principal", player.toString())
                    .body(MessageDigest.getInstance("SHA-256").digest(body == null ? EMPTY : body));
        }
    }
}
