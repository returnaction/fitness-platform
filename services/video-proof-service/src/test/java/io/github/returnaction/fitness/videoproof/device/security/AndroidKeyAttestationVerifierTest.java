package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.AttestationMode.LOCAL;
import static io.github.returnaction.fitness.videoproof.device.security.AttestationMode.STRICT;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.ATTESTATION_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_DEVICE_SIGNATURE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_REQUEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Enumerated;
import org.bouncycastle.asn1.ASN1Exception;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.DERSet;
import org.bouncycastle.asn1.DERTaggedObject;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Синтетическая PKI с настоящими подписями и локальным источником статусов. */
class AndroidKeyAttestationVerifierTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-04-10T12:00:00Z"), ZoneOffset.UTC);
    private static final UUID ID = UUID.fromString("913b13b8-3f53-4912-9fb5-cb976137c8b3");
    private static final String PACKAGE = "io.github.returnaction.fitness.mobile";
    private static final String SIGNER = "ab".repeat(32);
    private static final byte[] CHALLENGE = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
    private static final ASN1ObjectIdentifier DESCRIPTION = new ASN1ObjectIdentifier("1.3.6.1.4.1.11129.2.1.17");
    private static final ASN1ObjectIdentifier PROVISIONING = new ASN1ObjectIdentifier("1.3.6.1.4.1.11129.2.1.30");

    private KeyPair ca;
    private KeyPair device;
    private X509Certificate root;
    private AndroidRevocationList revocations;
    private HttpServer server;
    private volatile String status = """
        {"entries":{"ffff":{"status":"REVOKED"}}}
        """;
    private byte[] signature;
    private byte[] description;

    @BeforeEach
    void prepare() throws Exception {
        ca = key();
        device = key();
        root = issue(certificate("root", "root", ca, 1), ca);
        signature = sign(device, sha256(device));
        description = description(1, 1, CHALLENGE, PACKAGE, SIGNER);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = status.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        revocations = new AndroidRevocationList(
            new AndroidRevocationClient(HttpClient.newHttpClient(), uri, CLOCK, Duration.ofSeconds(3)), CLOCK);
    }

    @AfterEach
    void stop() {
        server.stop(0);
        revocations.close();
    }

    @ParameterizedTest
    @CsvSource({"STRICT, 1", "STRICT, 2", "LOCAL, 0"})
    void verifiesApplicationAndReturnsOnlyKeyFingerprintAndMode(AttestationMode mode, int level) throws Exception {
        description = description(level, level, CHALLENGE, PACKAGE, SIGNER);
        if (mode == LOCAL) {
            status = "disabled";
        }
        VerifiedDeviceKey verified = verifier(mode).verifyRegistration(ID, CHALLENGE, chain(), signature);

        assertThat(verified.spki()).isEqualTo(device.getPublic().getEncoded());
        assertThat(verified.fingerprint()).isEqualTo(sha256(device));
        assertThat(verified.mode()).isEqualTo(mode);
    }

    @Test
    void emptySignerListNeverGrantsDeviceTrust() throws Exception {
        AttestationTrust trust = new AttestationTrust(STRICT, Set.of(root), PACKAGE, Set.of(), true);
        var verifier = new AndroidKeyAttestationVerifier(trust, new DeviceSignatureVerifier(), revocations, CLOCK);
        reject(verifier, chain(), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void rejectsValidChainIssuedByUntrustedRoot() throws Exception {
        AndroidKeyAttestationVerifier trusted = verifier(STRICT);
        ca = key();
        root = issue(certificate("root", "root", ca, 1), ca);
        reject(trusted, chain(), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void rejectsSubstitutedRootEvenWithSameNameAndKey() throws Exception {
        byte[] replacement = issue(certificate("root", "root", ca, 5), ca).getEncoded();
        reject(verifier(STRICT), List.of(chain().getFirst(), replacement), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void rejectsModifiedCertificateSignature() throws Exception {
        List<byte[]> chain = chain();
        byte[] leaf = chain.getFirst();
        leaf[leaf.length - 1] ^= 1;
        reject(verifier(STRICT), chain, DEVICE_ATTESTATION_FAILED);
    }

    @ParameterizedTest
    @ValueSource(ints = {-120, 120})
    void rejectsCertificatesOutsideValidityWindow(int seconds) throws Exception {
        Clock shifted = Clock.offset(CLOCK, Duration.ofSeconds(seconds));
        reject(new AndroidKeyAttestationVerifier(trust(STRICT), new DeviceSignatureVerifier(), revocations, shifted),
            chain(), DEVICE_ATTESTATION_FAILED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "2"})
    void checksRevocationIncludingRoot(String serial) throws Exception {
        status = """
            {"entries":{"%s":{"status":"REVOKED"}}}
            """.formatted(serial);
        reject(verifier(STRICT), chain(), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void rejectsAbsentAndMalformedDescription() throws Exception {
        description = null;
        reject(verifier(STRICT), chain(), DEVICE_ATTESTATION_FAILED);
        description = new byte[0];
        reject(verifier(STRICT), chain(), DEVICE_ATTESTATION_FAILED);
        description = new byte[] {0x30, 0x7f};
        reject(verifier(STRICT), chain(), DEVICE_ATTESTATION_FAILED);
        description = new DERSequence().getEncoded();
        reject(verifier(STRICT), chain(), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void rejectsExcessiveDepthDuringAsn1Parsing() throws Exception {
        ASN1Encodable nested = new ASN1Integer(1);
        for (int i = 0; i < 100; i++) {
            nested = new DERSequence(nested);
        }
        byte[] encoded = nested.toASN1Primitive().getEncoded();
        // Этот DER корректен. Ошибка должна возникнуть до проверки формата KeyDescription или X.509.
        assertThrows(ASN1Exception.class, () -> ASN1Primitive.fromByteArray(encoded));
        description = encoded;
        reject(verifier(STRICT), chain(), DEVICE_ATTESTATION_FAILED);
        reject(verifier(LOCAL), List.of(encoded), INVALID_REQUEST);
    }

    @ParameterizedTest
    @EnumSource(AttestationMode.class)
    void rejectsWrongChallengePackageAndSigner(AttestationMode mode) throws Exception {
        AndroidKeyAttestationVerifier verifier = verifier(mode);
        description = description(1, 1, new byte[32], PACKAGE, SIGNER);
        reject(verifier, chain(), DEVICE_ATTESTATION_FAILED);
        description = description(1, 1, CHALLENGE, "another.package", SIGNER);
        reject(verifier, chain(), DEVICE_ATTESTATION_FAILED);
        description = description(1, 1, CHALLENGE, PACKAGE, "12".repeat(32));
        reject(verifier, chain(), DEVICE_ATTESTATION_FAILED);
    }

    @ParameterizedTest
    @CsvSource({"STRICT,0,1", "STRICT,1,0", "STRICT,0,0", "LOCAL,3,1", "LOCAL,1,3"})
    void rejectsEachDisallowedLevel(AttestationMode mode, int attestation, int keymaster) throws Exception {
        description = description(attestation, keymaster, CHALLENGE, PACKAGE, SIGNER);
        reject(verifier(mode), chain(), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void ignoresLaterAttestationAndRejectsAnotherKeyOnValidExtendedPath() throws Exception {
        KeyPair other = key();
        X509Certificate attested = issue(certificate("root", "attested", device, 3)
            .addExtension(DESCRIPTION, false, description), ca);
        byte[] wrong = description(0, 0, CHALLENGE, PACKAGE, SIGNER);
        X509Certificate sameKey = issue(certificate("attested", "device", device, 2)
            .addExtension(DESCRIPTION, false, wrong), device);
        AndroidKeyAttestationVerifier verifier = verifier(STRICT);
        List<byte[]> valid = List.of(sameKey.getEncoded(), attested.getEncoded(), root.getEncoded());
        assertThat(verifier.verifyRegistration(ID, CHALLENGE, valid, signature).spki())
            .isEqualTo(device.getPublic().getEncoded());

        X509Certificate substituted = issue(certificate("attested", "device", other, 2)
            .addExtension(DESCRIPTION, false, description), device);
        signature = sign(other, sha256(other));
        reject(verifier, List.of(substituted.getEncoded(), attested.getEncoded(), root.getEncoded()),
            DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void provisioningMustImmediatelyPrecedeAttestation() throws Exception {
        KeyPair intermediate = key();
        X509Certificate provisioning = issue(certificate("root", "provisioning", intermediate, 3)
            .addExtension(PROVISIONING, false, new byte[] {(byte) 0xa0}), ca);
        X509Certificate issued = issue(certificate("provisioning", "device", device, 2)
            .addExtension(DESCRIPTION, false, description), intermediate);
        AndroidKeyAttestationVerifier verifier = verifier(STRICT);
        List<byte[]> valid = List.of(issued.getEncoded(), provisioning.getEncoded(), root.getEncoded());
        assertThat(verifier.verifyRegistration(ID, CHALLENGE, valid, signature).mode()).isEqualTo(STRICT);

        KeyPair extra = key();
        X509Certificate gap = issue(certificate("provisioning", "gap", extra, 4), intermediate);
        X509Certificate leaf = issue(certificate("gap", "device", device, 2)
            .addExtension(DESCRIPTION, false, description), extra);
        reject(verifier, List.of(leaf.getEncoded(), gap.getEncoded(), provisioning.getEncoded(), root.getEncoded()),
            DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void statusFailureDoesNotDowngradeStrict() throws Exception {
        AndroidKeyAttestationVerifier verifier = verifier(STRICT);
        status = "not-json";
        reject(verifier, chain(), ATTESTATION_UNAVAILABLE);
        description = description(0, 0, CHALLENGE, PACKAGE, SIGNER);
        reject(verifier, chain(), DEVICE_ATTESTATION_FAILED);
    }

    @ParameterizedTest
    @EnumSource(AttestationMode.class)
    void rejectsAnotherSignatureAndIncorrectSignedHash(AttestationMode mode) throws Exception {
        signature = sign(key(), sha256(device));
        reject(verifier(mode), chain(), INVALID_DEVICE_SIGNATURE);
        signature = sign(device, new byte[32]);
        reject(verifier(mode), chain(), INVALID_DEVICE_SIGNATURE);
    }

    @Test
    void localRejectsRsa() throws Exception {
        device = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        reject(verifier(LOCAL), chain(), DEVICE_ATTESTATION_FAILED);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void rejectsTrailingBytesPemAndBrokenCertificatesWithoutExposingInput(CapturedOutput output) throws Exception {
        AndroidKeyAttestationVerifier verifier = verifier(LOCAL);
        List<byte[]> validChain = chain();
        byte[] leaf = validChain.getFirst();
        String certificate = Base64.getEncoder().encodeToString(leaf);
        String pem = "-----BEGIN CERTIFICATE-----\n" + certificate + "\n-----END CERTIFICATE-----";
        for (byte[] bad : List.of(Arrays.copyOf(leaf, leaf.length + 1), pem.getBytes(StandardCharsets.US_ASCII),
            new byte[] {1, 2, 3})) {
            DeviceVerificationException error = reject(verifier, List.of(bad, root.getEncoded()), INVALID_REQUEST);
            assertThat(error.getCause()).isNull();
            assertThat(error.getMessage()).isEqualTo("INVALID_REQUEST");
        }
        VerifiedDeviceKey verified = verifier.verifyRegistration(ID, CHALLENGE, validChain, signature);
        assertThat(verified.toString()).isEqualTo("VerifiedDeviceKey[mode=LOCAL]");
        Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
        assertThat(output.getAll()).doesNotContain(url.encodeToString(leaf), url.encodeToString(CHALLENGE),
            url.encodeToString(signature), url.encodeToString(validChain.getLast()));
        assertThat(output.getAll()).doesNotContain(certificate, new String(CHALLENGE, StandardCharsets.US_ASCII),
            Base64.getEncoder().encodeToString(signature), ID.toString());
    }

    private AndroidKeyAttestationVerifier verifier(AttestationMode mode) {
        return new AndroidKeyAttestationVerifier(trust(mode), new DeviceSignatureVerifier(), revocations, CLOCK);
    }

    private AttestationTrust trust(AttestationMode mode) {
        return new AttestationTrust(mode, Set.of(root), PACKAGE, Set.of(SIGNER), mode == STRICT);
    }

    private DeviceVerificationException reject(AndroidKeyAttestationVerifier verifier, List<byte[]> chain, Reason reason) {
        DeviceVerificationException error = assertThrows(DeviceVerificationException.class,
            () -> verifier.verifyRegistration(ID, CHALLENGE, chain, signature));
        assertThat(error.reason()).isEqualTo(reason);
        return error;
    }

    private List<byte[]> chain() throws Exception {
        JcaX509v3CertificateBuilder leaf = certificate("root", "device", device, 2);
        if (description != null) {
            leaf.addExtension(DESCRIPTION, false, description);
        }
        return List.of(issue(leaf, ca).getEncoded(), root.getEncoded());
    }

    private static KeyPair key() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        return generator.generateKeyPair();
    }

    private static byte[] sha256(KeyPair key) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(key.getPublic().getEncoded());
    }

    private static byte[] sign(KeyPair key, byte[] fingerprint) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update(DeviceSignatureVerifier.registrationBytes(ID, CHALLENGE, fingerprint));
        return signer.sign();
    }

    private static JcaX509v3CertificateBuilder certificate(String issuer, String name, KeyPair subject, int serial)
        throws Exception {
        Instant now = CLOCK.instant();
        int validity = name.equals("device") ? 60 : 3600;
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            new X500Name("CN=" + issuer), BigInteger.valueOf(serial),
            Date.from(now.minusSeconds(validity)), Date.from(now.plusSeconds(validity)),
            new X500Name("CN=" + name), subject.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(!name.equals("device")));
        return builder;
    }

    private static X509Certificate issue(X509v3CertificateBuilder builder, KeyPair issuer) throws Exception {
        return new JcaX509CertificateConverter().getCertificate(
            builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(issuer.getPrivate())));
    }

    private static byte[] description(int attestation, int keymaster, byte[] challenge, String name, String signer)
        throws Exception {
        DERSequence info = new DERSequence(new ASN1Encodable[] {
            new DEROctetString(name.getBytes(StandardCharsets.UTF_8)), new ASN1Integer(1)
        });
        DERSequence app = new DERSequence(new ASN1Encodable[] {
            new DERSet(info), new DERSet(new DEROctetString(HexFormat.of().parseHex(signer)))
        });
        DERTaggedObject appId = new DERTaggedObject(true, 709, new DEROctetString(app));
        return new DERSequence(new ASN1Encodable[] {
            new ASN1Integer(100), new ASN1Enumerated(attestation), new ASN1Integer(100),
            new ASN1Enumerated(keymaster), new DEROctetString(challenge), new DEROctetString(new byte[0]),
            new DERSequence(appId), new DERSequence()
        }).getEncoded();
    }
}
