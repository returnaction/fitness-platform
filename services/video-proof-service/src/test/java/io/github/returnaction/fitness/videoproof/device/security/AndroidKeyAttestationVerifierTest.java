package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.AttestationMode.LOCAL;
import static io.github.returnaction.fitness.videoproof.device.security.AttestationMode.STRICT;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.ATTESTATION_UNAVAILABLE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_DEVICE_SIGNATURE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_REQUEST;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.CLOCK;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.DESCRIPTION;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.PACKAGE;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.SIGNER;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.certificate;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.description;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.issue;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.key;
import static io.github.returnaction.fitness.videoproof.device.security.SyntheticAndroidKeys.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Exception;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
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
    private static final UUID ID = UUID.fromString("913b13b8-3f53-4912-9fb5-cb976137c8b3");
    private static final byte[] CHALLENGE = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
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
    void replayNeedsProofOfPossessionButNotFreshAttestationOrRevocation() throws Exception {
        status = "unavailable";
        Clock shifted = Clock.offset(CLOCK, Duration.ofMinutes(2));
        AndroidKeyAttestationVerifier verifier = new AndroidKeyAttestationVerifier(
            trust(STRICT), new DeviceSignatureVerifier(), revocations, shifted);
        byte[] registered = device.getPublic().getEncoded();
        List<byte[]> chain = chain();

        assertThat(verifier.verifyReplay(ID, CHALLENGE, chain, signature, registered)).isEqualTo(sha256(device));
        byte[] wrongSignature = sign(key(), sha256(device));
        DeviceVerificationException failure = assertThrows(DeviceVerificationException.class,
            () -> verifier.verifyReplay(ID, CHALLENGE, chain, wrongSignature, registered));
        assertThat(failure.reason()).isEqualTo(INVALID_DEVICE_SIGNATURE);
    }

    @Test
    void replayRejectsAnotherValidKeyAndMalformedNonLeafCertificate() throws Exception {
        AndroidKeyAttestationVerifier verifier = verifier(STRICT);
        List<byte[]> chain = chain();
        byte[] otherKey = key().getPublic().getEncoded();
        assertThrows(RegistrationChallengeConsumedException.class,
            () -> verifier.verifyReplay(ID, CHALLENGE, chain, signature, otherKey));

        List<byte[]> malformed = List.of(chain.getFirst(), new byte[]{1});
        DeviceVerificationException failure = assertThrows(DeviceVerificationException.class,
            () -> verifier.verifyReplay(ID, CHALLENGE, malformed, signature, device.getPublic().getEncoded()));
        assertThat(failure.reason()).isEqualTo(INVALID_REQUEST);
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

    private static byte[] sign(KeyPair key, byte[] fingerprint) throws Exception {
        return SyntheticAndroidKeys.sign(key, ID, CHALLENGE, fingerprint);
    }
}
