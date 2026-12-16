package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.CLOCK;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.DESCRIPTION;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.PACKAGE;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.SIGNER;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.certificate;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.description;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.issue;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.key;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.sha256;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.sign;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.videoproof.device.DeviceRegistrationIntegrationTest.SqlTrace;
import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceRequest;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.service.RegistrationChallengeService;
import io.github.returnaction.fitness.videoproof.playback.client.PlaybackAccessClient;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Проверяет HTTP, реальную аттестацию тестовой цепочки и SQL одной команды без транзакции теста. */
@Testcontainers
@MockitoBean(types = PlaybackAccessClient.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@MockitoBean(types = TaskScheduler.class)
class CaptureDeviceIntegrationTest {
    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
    private static KeyPair ca;
    private static X509Certificate root;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", SqlTrace.class::getName);
    }

    @TestBean
    private AttestationTrust attestationTrust;

    static AttestationTrust attestationTrust() throws Exception {
        ca = key();
        root = issue(certificate("root", "root", ca, 1), ca);
        return new AttestationTrust(AttestationMode.STRICT, Set.of(root), PACKAGE, Set.of(SIGNER), true);
    }

    @LocalServerPort
    private int port;
    @Autowired
    private RegistrationChallengeService registrationChallengeService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private ChallengeAccessClient challengeAccessClient;
    @MockitoSpyBean
    private AndroidKeyAttestationVerifier androidKeyAttestationVerifier;
    @MockitoBean
    private AndroidRevocationList androidRevocationList;

    private final UUID user = UUID.randomUUID();
    private final HttpClient client = HttpClient.newHttpClient();
    private RegistrationChallengeResponse issued;
    private KeyPair phone;
    private RegisterDeviceRequest request;
    private HttpServer server;
    private volatile int status = 200;

    @BeforeEach
    void prepare() throws Exception {
        when(clock.instant()).thenReturn(CLOCK.instant());
        issued = challenge();
        phone = key();
        request = signed(issued, phone);
        doAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            return call.callRealMethod();
        }).when(androidKeyAttestationVerifier).verifyRegistration(any(), any(), any(), any());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = """
                    {"entries":{"ffff":{"status":"REVOKED"}}}
                    """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        doAnswer(call -> {
            assertThat(isActualTransactionActive()).isFalse();
            try (AndroidRevocationList list = new AndroidRevocationList(
                new AndroidRevocationClient(HttpClient.newHttpClient(), uri, clock, Duration.ofSeconds(3)), clock)) {
                list.check(call.getArgument(0));
            }
            return null;
        }).when(androidRevocationList).check(any());
    }

    @AfterEach
    void close() {
        client.close();
        if (server != null) {
            server.stop(0);
        }
        verifyNoInteractions(challengeAccessClient);
    }

    @Test
    void lostResponseAfterCommitAndReplayAfterCertificateAndChallengeExpiry() throws Exception {
        when(clock.instant()).thenReturn(CLOCK.instant().plusNanos(123456789));
        post(user, request, 201);
        assertSql("select", "select", "insert", "update");
        assertThat(SqlTrace.statements.get(1)).contains("for update");
        assertThat(SqlTrace.statements.get(3)).contains("consumed_at", "device_id")
            .doesNotContain("user_id", "expires_at", "created_at", "idempotency_key");
        Instant registered = CLOCK.instant().plusNanos(123456000);
        byte[] fingerprint = sha256(phone);
        UUID id = jdbcTemplate.queryForObject("""
            select d.id, d.public_key, d.key_fingerprint, d.created_at, c.consumed_at, c.expires_at
              from trusted_capture_devices d join device_registration_challenges c on c.device_id = d.id
             where c.id = ? and c.user_id = d.user_id and d.user_id = ?
               and d.status = 'ACTIVE' and d.attestation_mode = 'STRICT' and d.revoked_at is null
            """, (rs, row) -> {
                assertThat(rs.getBytes(2)).isEqualTo(phone.getPublic().getEncoded());
                assertThat(rs.getBytes(3)).isEqualTo(fingerprint);
                assertThat(rs.getTimestamp(4).toInstant()).isEqualTo(registered);
                assertThat(rs.getTimestamp(5).toInstant()).isEqualTo(registered);
                assertThat(rs.getTimestamp(6).toInstant()).isEqualTo(issued.expiresAt());
                return rs.getObject(1, UUID.class);
            }, issued.registrationChallengeId(), user);

        when(clock.instant()).thenReturn(issued.expiresAt().plusSeconds(1));
        JsonNode replay = post(user, request, 200);
        assertSql("select", "select");
        String selected = SqlTrace.statements.get(1).split(" from ")[0];
        assertThat(selected).contains("public_key", "key_fingerprint", "attestation_mode", "status", "created_at")
            .doesNotContain("user_id", "revoked_at");
        assertThat(replay.size()).isEqualTo(3);
        assertThat(replay.path("deviceId").asString()).isEqualTo(id.toString());
        assertThat(replay.path("status").asString()).isEqualTo("ACTIVE");
        assertThat(Instant.parse(replay.path("registeredAt").asString())).isEqualTo(registered);
        verify(androidRevocationList).check(any());
        verify(androidKeyAttestationVerifier).verifyRegistration(any(), any(), any(), any());
        JsonNode denied = post(UUID.randomUUID(), request, 404);
        assertThat(denied.path("error").path("code").asString()).isEqualTo("registration_challenge_not_found");
        assertThat(denied.toString()).doesNotContain(id.toString());
        jdbcTemplate.update("delete from device_registration_challenges where id = ?", issued.registrationChallengeId());
        reject(user, request, 404, "registration_challenge_not_found");
        assertSql("select");
        assertThat(devices()).isOne();
    }

    @Test
    void rejectsWrongOwnerExpiredAndMissingChallengeBeforeCrypto() throws Exception {
        reject(UUID.randomUUID(), request, 404, "registration_challenge_not_found");
        assertSql("select");
        reject(user, new RegisterDeviceRequest(UUID.randomUUID(), request.certificateChain(), request.signature()),
            404, "registration_challenge_not_found");
        for (Instant time : List.of(issued.expiresAt(), issued.expiresAt().plusSeconds(1))) {
            when(clock.instant()).thenReturn(time);
            reject(user, request, 410, "registration_challenge_expired");
            assertSql("select");
        }
        verifyNoInteractions(androidKeyAttestationVerifier);
        assertUnused(issued);
    }

    @Test
    void rejectsBadProofAndUnavailableRevocationWithoutConsuming() throws Exception {
        reject(user, wrongSignature(), 422, "invalid_device_signature");
        assertSql("select");
        RegistrationChallengeResponse second = challenge();
        RegisterDeviceRequest other = signed(second, phone);
        reject(user, new RegisterDeviceRequest(second.registrationChallengeId(), request.certificateChain(),
            other.signature()), 422, "device_attestation_failed");
        assertSql("select");
        verifyNoInteractions(androidRevocationList);
        status = 503;
        reject(user, request, 503, "attestation_unavailable");
        assertSql("select");
        assertUnused(issued);
        assertUnused(second);
        assertThat(devices()).isZero();
        status = 200;
        post(user, request, 201);
        // Новый сертификат с другим challenge и прежним ключом имитирует повторное заверение ключа.
        reject(user, other, 409, "device_key_already_registered");
        assertSql("select", "select", "insert");
        assertUnused(second);
        post(user, signed(second, key()), 201);
        assertThat(devices()).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
            select count(*) from device_registration_challenges where user_id = ? and consumed_at is not null
            """, Integer.class, user)).isEqualTo(2);
    }

    @Test
    void replayRequiresPossessionActiveStatusAndCompatibleMode() throws Exception {
        post(user, request, 201);
        reject(user, signed(issued, key()), 409, "registration_challenge_consumed");
        assertSql("select", "select");
        reject(user, wrongSignature(), 422, "invalid_device_signature");
        assertSql("select", "select");
        jdbcTemplate.update("update trusted_capture_devices set attestation_mode = 'LOCAL' where user_id = ?", user);
        reject(user, request, 409, "device_registration_required");
        assertSql("select", "select");
        jdbcTemplate.update("""
            update trusted_capture_devices set attestation_mode = 'STRICT', status = 'REVOKED', revoked_at = now()
             where user_id = ?
            """, user);
        reject(user, request, 409, "device_revoked");
        assertSql("select", "select");
        assertThat(devices()).isOne();
    }

    @Test
    void tenthRequestIncludesReplayAndEleventhDoesNoSqlOrCrypto() throws Exception {
        post(user, request, 201);
        for (int i = 1; i < 10; i++) {
            post(user, request, 200);
        }
        RegistrationChallengeResponse next = challenge();
        RegisterDeviceRequest fresh = signed(next, key());
        reject(user, fresh, 429, "registration_rate_limit_exceeded");
        assertSql();
        verify(androidKeyAttestationVerifier).verifyRegistration(any(), any(), any(), any());
        verify(androidKeyAttestationVerifier, times(9)).verifyReplay(any(), any(), any(), any(), any());
        assertUnused(next);
        for (int i = 2; i < 10; i++) {
            challenge();
        }
    }

    private RegistrationChallengeResponse challenge() {
        return registrationChallengeService.issue(user, UUID.randomUUID()).response();
    }

    private RegisterDeviceRequest signed(RegistrationChallengeResponse source, KeyPair device) throws Exception {
        byte[] challenge = Base64.getUrlDecoder().decode(source.challenge());
        UUID id = source.registrationChallengeId();
        X509Certificate leaf = issue(certificate("root", "device", device, 2)
            .addExtension(DESCRIPTION, false, description(1, 1, challenge, PACKAGE, SIGNER)), ca);
        return new RegisterDeviceRequest(id, List.of(URL.encodeToString(leaf.getEncoded()),
            URL.encodeToString(root.getEncoded())), URL.encodeToString(sign(device, id, challenge, sha256(device))));
    }

    private RegisterDeviceRequest wrongSignature() throws Exception {
        return new RegisterDeviceRequest(issued.registrationChallengeId(), request.certificateChain(),
            signed(issued, key()).signature());
    }

    private JsonNode post(UUID owner, RegisterDeviceRequest body, int expected) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256),
            new JWTClaimsSet.Builder().subject(owner.toString()).build());
        jwt.sign(new ECDSASigner(new ECKeyGenerator(Curve.P_256).generate()));
        HttpRequest http = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/video-proof/devices"))
            .header("Authorization", "Bearer " + jwt.serialize()).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(body))).build();
        SqlTrace.statements.clear();
        HttpResponse<byte[]> response = client.send(http, HttpResponse.BodyHandlers.ofByteArray());
        JsonNode json = objectMapper.readTree(response.body());
        assertThat(response.statusCode()).as(json.path("error").path("code").asString("")).isEqualTo(expected);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        if (expected == 429) {
            assertThat(response.headers().firstValue("Retry-After")).contains("60");
        }
        return json;
    }

    private void reject(UUID owner, RegisterDeviceRequest body, int expected, String code) throws Exception {
        JsonNode error = post(owner, body, expected).path("error");
        assertThat(error.path("code").asString()).isEqualTo(code);
        assertThat(error.path("requestId").asString()).isNotBlank();
    }

    private void assertSql(String... verbs) {
        assertThat(SqlTrace.statements).extracting(sql -> sql.split(" ", 2)[0]).containsExactly(verbs);
    }

    private int devices() {
        return jdbcTemplate.queryForObject("select count(*) from trusted_capture_devices where user_id = ?",
            Integer.class, user);
    }

    private void assertUnused(RegistrationChallengeResponse source) {
        assertThat(jdbcTemplate.queryForObject("""
            select consumed_at is null and device_id is null from device_registration_challenges where id = ?
            """, Boolean.class, source.registrationChallengeId())).isTrue();
    }
}
