package io.github.returnaction.fitness.challenge.shared.grpc;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadOutcome.AUTHORIZED;
import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.ALLOWED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.returnaction.fitness.challenge.discovery.client.AccountsProfileClient;
import io.github.returnaction.fitness.challenge.publication.client.catalog.ExerciseCatalogClient;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.BeginProofUploadRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.ChallengeTaskAccessServiceGrpc.ChallengeTaskAccessServiceBlockingStub;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessRequest;
import io.github.returnaction.fitness.contracts.challenge.task.access.v1.CheckTaskAccessResponse;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContextBuilder;
import java.math.BigInteger;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Проверяет права на реальном gRPC-сервере Challenge с одноразовыми сертификатами. */
@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
@DirtiesContext
@Sql("/migration/proof-task.sql")
class MutualTlsIntegrationTest {

    private static final String VIDEO_PROOF = "spiffe://fitness.local/video-proof-service";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired JdbcClient jdbc;
    @MockitoBean AccountsProfileClient accounts;
    @MockitoBean CoinReservationClient coins;
    @MockitoBean ExerciseCatalogClient catalog;

    private static KeyPair ca;
    private static X509Certificate root;
    private static int port;
    @TempDir static Path directory;
    private ManagedChannel channel;

    private final CheckTaskAccessRequest task = CheckTaskAccessRequest.newBuilder()
        .setUserId("11111111-1111-4111-8111-111111111111")
        .setTaskId("22222222-2222-4222-8222-222222222222")
        .build();
    private final BeginProofUploadRequest upload = BeginProofUploadRequest.newBuilder()
        .setUserId(task.getUserId())
        .setTaskId(task.getTaskId())
        .setOperationId(UUID.randomUUID().toString())
        .setSubmissionId(UUID.randomUUID().toString())
        .build();

    /** Сертификат сервера разрешает только DNS-имя localhost, чтобы проверить отказ для IP. */
    @BeforeAll
    static void certificates() throws Exception {
        ca = keyPair();
        root = certificate(ca, ca, "CA", null);
        KeyPair serverKey = keyPair();
        X509Certificate serverCert = certificate(ca, serverKey, "localhost",
            new GeneralName(GeneralName.dNSName, "localhost"));
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        pem(directory.resolve("server.pem"), serverCert);
        pem(directory.resolve("server.key"), serverKey.getPrivate());
        pem(directory.resolve("ca.pem"), root);
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("challenge.grpc.port", () -> port);
        registry.add("challenge.grpc.certificate", () -> directory.resolve("server.pem").toString());
        registry.add("challenge.grpc.private-key", () -> directory.resolve("server.key").toString());
        registry.add("challenge.grpc.trust-certificate", () -> directory.resolve("ca.pem").toString());
    }

    @AfterEach
    void disconnect() {
        if (channel != null) {
            channel.shutdownNow();
        }
    }

    @Test
    void videoProofChecksAccessAndRecoversCommittedAuthorization() throws Exception {
        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        CheckTaskAccessResponse response = client.checkTaskAccess(task);
        assertThat(response.getDecision()).isEqualTo(ALLOWED);
        assertThat(response.getChallengeId()).isEqualTo("33333333-3333-4333-8333-333333333333");
        assertThat(authorizationIds()).isEmpty();

        var result = client.beginProofUpload(upload);
        assertThat(result.getOutcome()).isEqualTo(AUTHORIZED);
        assertThat(result.getOperationId()).isEqualTo(upload.getOperationId());
        var authorization = result.getAuthorization();
        assertThat(authorization.getSubmissionId()).isEqualTo(upload.getSubmissionId());
        assertThat(authorization.getChallengeId()).isEqualTo(response.getChallengeId());
        assertThat(authorization.getTaskDeadlineAt()).isEqualTo(response.getDeadlineAt());
        assertThat(authorization.getTaskSnapshot().getExerciseName()).isEqualTo("Push-ups");
        assertThat(authorizationIds()).containsExactly(authorization.getAuthorizationId());
        assertThat(client.beginProofUpload(upload)).isEqualTo(result);
        assertThat(authorizationIds()).containsExactly(authorization.getAuthorizationId());
        verifyNoInteractions(accounts, coins, catalog);
    }

    @Test
    void rejectsAnotherTrustedService() throws Exception {
        assertRejected(connect("localhost", ca, "spiffe://fitness.local/identity-service"),
            Status.Code.PERMISSION_DENIED);
    }

    @Test
    void rejectsClientWithoutCertificate() throws Exception {
        assertRejected(connect("localhost", null, null), Status.Code.UNAVAILABLE);
    }

    @Test
    void rejectsVideoProofCertificateFromUnknownIssuer() throws Exception {
        assertRejected(connect("localhost", keyPair(), VIDEO_PROOF), Status.Code.UNAVAILABLE);
    }

    @Test
    void rejectsServerNameOutsideSan() throws Exception {
        assertRejected(connect("127.0.0.1", ca, VIDEO_PROOF), Status.Code.UNAVAILABLE);
    }

    /** Оба RPC недоступны даже для корректного запроса по открытому заданию. */
    private void assertRejected(ChallengeTaskAccessServiceBlockingStub client, Status.Code expected) {
        assertThatThrownBy(() -> client.checkTaskAccess(task))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(expected));
        assertThatThrownBy(() -> client.beginProofUpload(upload))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(expected));
        assertThat(authorizationIds()).isEmpty();
    }

    private List<String> authorizationIds() {
        return jdbc.sql("SELECT id::text FROM challenge_proof_authorizations").query(String.class).list();
    }

    /** Клиент доверяет одному корню сервера даже в сценарии с чужим издателем клиента. */
    private ChallengeTaskAccessServiceBlockingStub connect(String host, KeyPair issuer, String identity) throws Exception {
        SslContextBuilder tls = GrpcSslContexts.forClient().trustManager(root);
        if (issuer != null) {
            KeyPair client = keyPair();
            X509Certificate clientCert = certificate(issuer, client, "Video Proof",
                new GeneralName(GeneralName.uniformResourceIdentifier, identity));
            tls.keyManager(client.getPrivate(), clientCert);
        }
        channel = NettyChannelBuilder.forAddress(host, port).sslContext(tls.build()).build();
        return ChallengeTaskAccessServiceGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
    }

    /** Создаёт отдельную пару ключей для каждого участника. */
    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** Записывает ключ или сертификат для загрузки сервером из временного каталога. */
    private static void pem(Path file, Object value) throws Exception {
        try (JcaPEMWriter writer = new JcaPEMWriter(Files.newBufferedWriter(file))) {
            writer.writeObject(value);
        }
    }

    /** Выпускает временный корневой сертификат или сертификат участника с заданным SAN. */
    private static X509Certificate certificate(KeyPair issuer, KeyPair key, String name, GeneralName san) throws Exception {
        Instant now = Instant.now();
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            new X500Name("CN=CA"),
            new BigInteger(128, new SecureRandom()),
            Date.from(now.minusSeconds(60)),
            Date.from(now.plusSeconds(3600)),
            new X500Name("CN=" + name),
            key.getPublic()
        );
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(san == null));
        if (san != null) {
            builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(san));
        }
        return new JcaX509CertificateConverter().getCertificate(
            builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(issuer.getPrivate())));
    }
}
