package io.github.returnaction.fitness.videoproof.shared.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.CheckReviewAdmissionResponse;
import io.github.returnaction.fitness.contracts.challenge.review.admission.v1.ReviewAdmissionStatus;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsRequest;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.CountPushUpsResponse;
import io.github.returnaction.fitness.contracts.video.proof.analysis.v1.VideoProofAnalysisGrpc;
import io.github.returnaction.fitness.videoproof.analysis.grpc.VideoProofAnalysisGrpcService;
import io.github.returnaction.fitness.videoproof.analysis.repository.AnalysisAssetRepository;
import io.github.returnaction.fitness.videoproof.analysis.repository.projection.AnalysisAssetRow;
import io.github.returnaction.fitness.videoproof.analysis.workspace.AnalysisWorkspace;
import io.github.returnaction.fitness.videoproof.preparation.client.ChallengeAccessClient;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Проверяет доступ к реальному серверу Video Proof с одноразовыми сертификатами. */
class MutualTlsIntegrationTest {

    private static final String MODERATION = "spiffe://fitness.local/moderation-service";
    private static final String CHALLENGE = "spiffe://fitness.local/challenge-service";

    private int port;
    private X509Certificate root;

    /** Только доверенная Moderation доходит до обработчика, даже если у всех клиентов один CN. */
    @Test
    void allowsOnlyModerationWithTrustedCertificate(@TempDir Path directory) throws Exception {
        KeyPair ca = keyPair();
        root = certificate(ca, ca, "CA", null);
        KeyPair server = keyPair();
        pem(directory.resolve("server.pem"), certificate(ca, server, "Video Proof",
            new GeneralName(GeneralName.iPAddress, "127.0.0.1")));
        pem(directory.resolve("server.key"), server.getPrivate());
        pem(directory.resolve("ca.pem"), root);
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        AnalysisAssetRepository analysisAssetRepo = mock(AnalysisAssetRepository.class);
        ChallengeAccessClient challengeAccessClient = mock(ChallengeAccessClient.class);
        AnalysisWorkspace analysisWorkspace = mock(AnalysisWorkspace.class);
        AnalysisAssetRow asset = mock(AnalysisAssetRow.class);
        when(asset.getTaskId()).thenReturn(UUID.randomUUID());
        when(analysisAssetRepo.findPushUps(any(), any())).thenReturn(Optional.of(asset));
        when(challengeAccessClient.checkReviewAdmission(any())).thenReturn(CheckReviewAdmissionResponse.newBuilder()
            .setStatus(ReviewAdmissionStatus.ACTIVE).setAdmissionVersion(1).build());
        new ApplicationContextRunner()
            .withPropertyValues("spring.profiles.active=local",
                "video-proof.ai-analysis.enabled=false",
                "video-proof.grpc.address=127.0.0.1",
                "video-proof.grpc.port=" + port,
                "video-proof.grpc.certificate=" + directory.resolve("server.pem"),
                "video-proof.grpc.private-key=" + directory.resolve("server.key"),
                "video-proof.grpc.trust-certificate=" + directory.resolve("ca.pem"))
            .withUserConfiguration(SecureGrpcServer.class, VideoProofAnalysisGrpcService.class)
            .withBean(AnalysisAssetRepository.class, () -> analysisAssetRepo)
            .withBean(ChallengeAccessClient.class, () -> challengeAccessClient)
            .withBean(AnalysisWorkspace.class, () -> analysisWorkspace)
            .run(context -> {
                assertThat(context.getBean(SecureGrpcServer.class).isRunning()).isTrue();
                assertRejected(ca, CHALLENGE, Status.Code.PERMISSION_DENIED);
                assertRejected(null, null, Status.Code.UNAVAILABLE);
                assertRejected(keyPair(), MODERATION, Status.Code.UNAVAILABLE);
                verifyNoInteractions(analysisAssetRepo, challengeAccessClient, analysisWorkspace);
                assertThat(count(ca, MODERATION).hasNoEstimate()).isTrue();
                verify(challengeAccessClient).checkReviewAdmission(any());
                verifyNoInteractions(analysisWorkspace);
            });
    }

    /** Отличает отказ по правам доверенного клиента от ошибки установки mTLS. */
    private void assertRejected(KeyPair issuer, String identity, Status.Code expected) {
        assertThatThrownBy(() -> count(issuer, identity))
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                assertThat(failure.getStatus().getCode()).isEqualTo(expected));
    }

    /** Выполняет один RPC по новому соединению с заданным клиентским сертификатом или без него. */
    private CountPushUpsResponse count(KeyPair issuer, String identity) throws Exception {
        SslContextBuilder tls = GrpcSslContexts.forClient().trustManager(root);
        if (issuer != null) {
            KeyPair client = keyPair();
            tls.keyManager(client.getPrivate(), certificate(issuer, client, "Moderation",
                new GeneralName(GeneralName.uniformResourceIdentifier, identity)));
        }
        ManagedChannel channel = NettyChannelBuilder.forAddress("127.0.0.1", port).sslContext(tls.build()).build();
        try {
            CountPushUpsRequest request = CountPushUpsRequest.newBuilder()
                .setSubmissionId(UUID.randomUUID().toString()).setAssetId(UUID.randomUUID().toString())
                .setAdmissionId(UUID.randomUUID().toString()).setAssetGeneration(1).setAdmissionVersion(1).build();
            return VideoProofAnalysisGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS)
                .countPushUps(request);
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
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
