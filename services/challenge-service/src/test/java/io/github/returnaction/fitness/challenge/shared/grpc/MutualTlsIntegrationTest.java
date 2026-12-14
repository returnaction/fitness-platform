package io.github.returnaction.fitness.challenge.shared.grpc;

import static io.github.returnaction.fitness.contracts.challenge.task.access.v1.TaskAccessDecision.ALLOWED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.challenge.access.dto.TaskAccessDecision;
import io.github.returnaction.fitness.challenge.access.grpc.ChallengeTaskAccessGrpcService;
import io.github.returnaction.fitness.challenge.access.service.ChallengeTaskAccessService;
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
import java.util.Optional;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/** Проверяет права на реальном gRPC-сервере Challenge с одноразовыми сертификатами. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MutualTlsIntegrationTest {

    private static final String VIDEO_PROOF = "spiffe://fitness.local/video-proof-service";

    private final ChallengeTaskAccessService access = mock(ChallengeTaskAccessService.class);
    private KeyPair ca;
    private X509Certificate root;
    private SecureGrpcServer server;
    private int port;
    private ManagedChannel channel;

    /** Сертификат сервера разрешает только DNS-имя localhost, чтобы проверить отказ для IP. */
    @BeforeAll
    void start(@TempDir Path directory) throws Exception {
        ca = keyPair();
        root = certificate(ca, ca, "CA", null);
        KeyPair serverKey = keyPair();
        X509Certificate serverCert = certificate(ca, serverKey, "localhost",
            new GeneralName(GeneralName.dNSName, "localhost"));
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        server = new SecureGrpcServer(new ChallengeTaskAccessGrpcService(access), "127.0.0.1", port,
            pem(directory.resolve("server.pem"), serverCert),
            pem(directory.resolve("server.key"), serverKey.getPrivate()),
            pem(directory.resolve("ca.pem"), root));
        server.start();
    }

    @AfterEach
    void disconnect() {
        if (channel != null) {
            channel.shutdownNow();
        }
    }

    @AfterAll
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void videoProofCanCheckAccessButCannotBeginUpload() throws Exception {
        UUID player = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        Instant now = Instant.now();
        when(access.checkTaskAccess(player, task)).thenReturn(Optional.of(
            new TaskAccessDecision(TaskAccessDecision.Outcome.ALLOWED, now, now.plusSeconds(60), challenge)));

        ChallengeTaskAccessServiceBlockingStub client = connect("localhost", ca, VIDEO_PROOF);
        CheckTaskAccessResponse response = client.checkTaskAccess(request(player, task));
        assertThat(response.getDecision()).isEqualTo(ALLOWED);
        assertThat(response.getChallengeId()).isEqualTo(challenge.toString());
        verify(access).checkTaskAccess(player, task);

        assertThatThrownBy(() -> client.beginProofUpload(BeginProofUploadRequest.getDefaultInstance()))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.PERMISSION_DENIED));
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

    /** Проверяет, что отказ произошёл до вызова прикладного сервиса. */
    private void assertRejected(ChallengeTaskAccessServiceBlockingStub client, Status.Code expected) {
        UUID player = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        assertThatThrownBy(() -> client.checkTaskAccess(request(player, task)))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(expected));
        verify(access, never()).checkTaskAccess(player, task);
    }

    /** Во всех сценариях отправляем корректные UUID. */
    private static CheckTaskAccessRequest request(UUID player, UUID task) {
        return CheckTaskAccessRequest.newBuilder()
            .setUserId(player.toString())
            .setTaskId(task.toString())
            .build();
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
    private static String pem(Path file, Object value) throws Exception {
        try (JcaPEMWriter writer = new JcaPEMWriter(Files.newBufferedWriter(file))) {
            writer.writeObject(value);
        }
        return file.toString();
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
