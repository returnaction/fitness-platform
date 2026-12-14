package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_DEVICE_SIGNATURE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Проверяет регистрацию на собственных парах ключей и общем векторе операции 3. */
class DeviceSignatureVerifierTest {
    private static final UUID ID = UUID.fromString("bd587528-3063-4302-83d2-fade14c5020f");
    private static final Base64.Decoder BASE64_URL = Base64.getUrlDecoder();
    private final DeviceSignatureVerifier verifier = new DeviceSignatureVerifier();
    private final byte[] challenge = new RegistrationChallengeGenerator().generate();

    @Test
    void acceptsRegistrationAndReturnsFingerprint() throws GeneralSecurityException {
        KeyPair keys = ecKey("secp256r1");
        byte[] fingerprint = sha256(keys.getPublic().getEncoded());
        byte[] signature = sign(keys, fingerprint);

        assertThat(verifier.verifyRegistration(ID, challenge, keys.getPublic(), signature)).isEqualTo(fingerprint);
    }

    @Test
    void rejectsAnotherSignerEvenWithCorrectFingerprint() throws GeneralSecurityException {
        PublicKey key = ecKey("secp256r1").getPublic();
        byte[] signature = sign(ecKey("secp256r1"), sha256(key.getEncoded()));

        assertInvalidSignature(ID, challenge, key, signature);
    }

    @Test
    void bindsRegistrationToIdChallengeAndPublicKey() throws GeneralSecurityException {
        KeyPair keys = ecKey("secp256r1");
        PublicKey key = keys.getPublic();
        byte[] signature = sign(keys, sha256(key.getEncoded()));
        byte[] changed = challenge.clone();
        changed[0] ^= 1;

        assertInvalidSignature(UUID.randomUUID(), challenge, key, signature);
        assertInvalidSignature(ID, changed, key, signature);
        assertInvalidSignature(ID, challenge, ecKey("secp256r1").getPublic(), signature);
    }

    @Test
    void rejectsCorrectSignerWithWrongFingerprint() throws GeneralSecurityException {
        KeyPair keys = ecKey("secp256r1");
        byte[] fingerprint = sha256(keys.getPublic().getEncoded());
        fingerprint[0] ^= 1;

        assertInvalidSignature(ID, challenge, keys.getPublic(), sign(keys, fingerprint));
    }

    @ParameterizedTest
    @ValueSource(strings = {"3006", "3006020100020100", "0500", "300602010102010100"})
    void rejectsMalformedOrZeroSignature(String hex) throws GeneralSecurityException {
        assertInvalidSignature(ID, challenge, ecKey("secp256r1").getPublic(), HexFormat.of().parseHex(hex));
    }

    @ParameterizedTest
    @ValueSource(strings = {"RSA", "secp384r1"})
    void rejectsUnsupportedKeyBeforeSignatureCheck(String algorithm) throws GeneralSecurityException {
        KeyPair keys = algorithm.equals("RSA") ? KeyPairGenerator.getInstance("RSA").generateKeyPair() : ecKey(algorithm);
        byte[] signature = sign(keys, sha256(keys.getPublic().getEncoded()));

        DeviceVerificationException failure = assertThrows(DeviceVerificationException.class,
            () -> verifier.verifyRegistration(ID, challenge, keys.getPublic(), signature));
        assertThat(failure.reason()).isEqualTo(DEVICE_ATTESTATION_FAILED);
    }

    @Test
    void matchesRegistrationVectorAndRejectsMissingPositiveIntegerPadding() throws GeneralSecurityException {
        Path path = Path.of("../../contracts/examples/video-proof-v1/vectors.json");
        JsonNode examples = JsonMapper.builder().build().readTree(path.toFile());
        JsonNode registration = examples.get("vectors").get(0);
        assertThat(registration.get("operation").asInt()).isEqualTo(3);
        JsonNode body = registration.get("body");
        UUID id = UUID.fromString(body.get("registrationChallengeId").asString());
        byte[] nonce = BASE64_URL.decode(examples.get("challenge").asString());
        byte[] der = BASE64_URL.decode(body.get("certificateChain").get(0).asString());
        PublicKey key = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der))
            .getPublicKey();
        byte[] signature = BASE64_URL.decode(body.get("signature").asString());
        assertThat(key.getEncoded()).isEqualTo(BASE64_URL.decode(examples.get("publicKeySpki").asString()));

        byte[] fingerprint = verifier.verifyRegistration(id, nonce, key, signature);
        byte[] message = DeviceSignatureVerifier.registrationBytes(id, nonce, fingerprint);
        assertThat(message).isEqualTo(BASE64_URL.decode(registration.get("signingBytes").asString()));
        assertThat(sha256(message)).isEqualTo(BASE64_URL.decode(registration.get("signingSha256").asString()));

        // Удаление знакового нуля превращает r в отрицательный INTEGER с той же беззнаковой величиной.
        assertThat(signature[4]).isZero();
        byte[] negativeR = Arrays.copyOf(signature, signature.length - 1);
        negativeR[1]--;
        negativeR[3]--;
        System.arraycopy(signature, 5, negativeR, 4, signature.length - 5);
        assertInvalidSignature(id, nonce, key, negativeR);
        assertInvalidSignature(id, nonce, key, Arrays.copyOf(signature, signature.length + 2));
    }

    @Test
    void verifiesConcurrentRegistrationsIndependently() throws Exception {
        CyclicBarrier start = new CyclicBarrier(8);
        List<Callable<Void>> requests = new ArrayList<>();
        for (int i = 0; i < start.getParties(); i++) {
            KeyPair keys = ecKey("secp256r1");
            byte[] fingerprint = sha256(keys.getPublic().getEncoded());
            byte[] signature = sign(keys, fingerprint);
            requests.add(() -> {
                start.await(5, TimeUnit.SECONDS);
                assertThat(verifier.verifyRegistration(ID, challenge, keys.getPublic(), signature)).isEqualTo(fingerprint);
                return null;
            });
        }
        try (ExecutorService executor = Executors.newFixedThreadPool(start.getParties())) {
            for (Future<Void> result : executor.invokeAll(requests, 10, TimeUnit.SECONDS)) {
                result.get();
            }
        }
    }

    private void assertInvalidSignature(UUID id, byte[] nonce, PublicKey key, byte[] signature) {
        DeviceVerificationException failure = assertThrows(DeviceVerificationException.class,
            () -> verifier.verifyRegistration(id, nonce, key, signature));
        assertThat(failure.reason()).isEqualTo(INVALID_DEVICE_SIGNATURE);
    }

    private byte[] sign(KeyPair keys, byte[] fingerprint) throws GeneralSecurityException {
        String algorithm = keys.getPrivate().getAlgorithm().equals("RSA") ? "SHA256withRSA" : "SHA256withECDSA";
        Signature signer = Signature.getInstance(algorithm);
        signer.initSign(keys.getPrivate());
        signer.update(DeviceSignatureVerifier.registrationBytes(ID, challenge, fingerprint));
        return signer.sign();
    }

    private static KeyPair ecKey(String curve) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec(curve));
        return generator.generateKeyPair();
    }

    private static byte[] sha256(byte[] input) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }
}
