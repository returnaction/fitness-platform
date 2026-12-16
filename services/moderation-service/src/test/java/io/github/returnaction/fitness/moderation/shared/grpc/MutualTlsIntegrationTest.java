package io.github.returnaction.fitness.moderation.shared.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.CheckPlaybackAccessRequest;
import io.github.returnaction.fitness.contracts.moderation.playback.access.v1.ModerationPlaybackAccessGrpc;
import io.github.returnaction.fitness.contracts.video.review.events.v1.DeliverBatchRequest;
import io.github.returnaction.fitness.contracts.video.review.events.v1.VideoReviewEventsGrpc;
import io.github.returnaction.fitness.moderation.admission.grpc.VideoReviewEventsGrpcService;
import io.github.returnaction.fitness.moderation.admission.service.AdmissionService;
import io.github.returnaction.fitness.moderation.review.grpc.PlaybackAccessService;
import io.github.returnaction.fitness.moderation.review.repository.ReviewCaseRepository;
import io.github.returnaction.fitness.moderation.review.service.ReviewService;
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
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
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

/** Проверяет доступ к реальному серверу Video Proof с одноразовыми сертификатами. */
class MutualTlsIntegrationTest {

    private static final String VIDEO = "spiffe://fitness.local/video-proof-service";
    private static final String CHALLENGE = "spiffe://fitness.local/challenge-service";
    private X509Certificate root;
    private int port;

    @Test
    void separatesServiceIdentitiesAtTheServer(@TempDir Path directory) throws Exception {
        KeyPair ca = keyPair();
        root = certificate(ca, ca, "CA", null);
        KeyPair keys = keyPair();
        pem(directory.resolve("server.pem"), certificate(ca, keys, "Moderation",
            new GeneralName(GeneralName.iPAddress, "127.0.0.1")));
        pem(directory.resolve("server.key"), keys.getPrivate());
        pem(directory.resolve("ca.pem"), root);
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        ReviewProperties.Server grpc = new ReviewProperties.Server("127.0.0.1", port,
            directory.resolve("server.pem").toString(), directory.resolve("server.key").toString(),
            directory.resolve("ca.pem").toString());
        ReviewProperties properties = new ReviewProperties(grpc, null, null, null, null);
        SecureGrpcServer server = new SecureGrpcServer(
            new PlaybackAccessService(mock(ReviewCaseRepository.class), mock(ReviewService.class), Clock.systemUTC()),
            new VideoReviewEventsGrpcService(mock(AdmissionService.class)),
            properties
        );
        server.start();
        try {
            // Пустой запрос доходит до валидации только у доверенного отправителя.
            check(ca, VIDEO, Status.Code.PERMISSION_DENIED, Status.Code.INVALID_ARGUMENT);
            check(ca, CHALLENGE, Status.Code.INVALID_ARGUMENT, Status.Code.PERMISSION_DENIED);
            check(ca, "spiffe://fitness.local/accounts-service", Status.Code.PERMISSION_DENIED, Status.Code.PERMISSION_DENIED);
            check(null, null, Status.Code.UNAVAILABLE, Status.Code.UNAVAILABLE);
        } finally {
            server.stop();
        }
    }

    private void check(KeyPair issuer, String identity, Status.Code eventStatus, Status.Code playbackStatus)
            throws Exception {
        SslContextBuilder tls = GrpcSslContexts.forClient().trustManager(root);
        if (issuer != null) {
            KeyPair client = keyPair();
            tls.keyManager(client.getPrivate(), certificate(issuer, client, "Caller",
                new GeneralName(GeneralName.uniformResourceIdentifier, identity)));
        }
        ManagedChannel channel = NettyChannelBuilder.forAddress("127.0.0.1", port).sslContext(tls.build()).build();
        try {
            assertThatThrownBy(() -> VideoReviewEventsGrpc.newBlockingStub(channel)
                .withDeadlineAfter(5, TimeUnit.SECONDS).deliverBatch(DeliverBatchRequest.getDefaultInstance()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                    assertThat(failure.getStatus().getCode()).isEqualTo(eventStatus));
            assertThatThrownBy(() -> ModerationPlaybackAccessGrpc.newBlockingStub(channel)
                .withDeadlineAfter(5, TimeUnit.SECONDS).checkPlaybackAccess(CheckPlaybackAccessRequest.getDefaultInstance()))
                .isInstanceOfSatisfying(StatusRuntimeException.class, failure ->
                    assertThat(failure.getStatus().getCode()).isEqualTo(playbackStatus));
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
