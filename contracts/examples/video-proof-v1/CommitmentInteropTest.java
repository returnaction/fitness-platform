package io.github.returnaction.fitness.videoproof.capture.service;

import io.github.returnaction.fitness.mobile.CaptureCommitment;
import io.github.returnaction.fitness.mobile.DeviceRegistrationKeys;
import io.github.returnaction.fitness.videoproof.device.security.DeviceSignatureVerifier;
import io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.UUID;

/** Операция 7 между собранными классами Android и Video Proof. Только ключ заменён на временный. */
public final class CommitmentInteropTest {

    /** Подписывает init и две связанные медиачасти на Kotlin и проверяет каждую на Java. */
    public static void main(String[] args) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair key = generator.generateKeyPair();
        DeviceRegistrationKeys keys = new DeviceRegistrationKeys(
            alias -> key.getPrivate(),
            (alias, challenge) -> { throw new AssertionError("Unexpected registration"); }
        );
        CaptureCommitment android = CaptureCommitment.INSTANCE;
        DeviceSignatureVerifier verifier = new DeviceSignatureVerifier();
        UUID registration = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID device = UUID.randomUUID();
        byte[] previousAndroid = null;
        byte[] previousServer = null;
        for (int number = -1; number <= 1; number++) {
            int duration = switch (number) {
                case -1 -> 0;
                case 0 -> 10000;
                default -> 3000;
            };
            byte[] content = new byte[1024 + number];
            byte[] digest = android.hash(content);
            byte[] message = android.message(attempt, device, number, content.length, duration, digest, previousAndroid);
            byte[] signature = Base64.getUrlDecoder().decode(keys.signCapture("test", registration, message));
            byte[] expected = CommitmentHashCalculator.signingBytes(attempt, device, number, content.length,
                duration, MessageDigest.getInstance("SHA-256").digest(content), previousServer);
            verifier.verify(key.getPublic(), expected, signature);
            previousAndroid = android.hash(message);
            previousServer = CommitmentHashCalculator.hash(expected);
            if (!MessageDigest.isEqual(previousAndroid, previousServer)) {
                throw new AssertionError("Different commitment hashes");
            }
            expected[expected.length - 1] ^= 1;
            try {
                verifier.verify(key.getPublic(), expected, signature);
                throw new AssertionError("Accepted modified commitment");
            } catch (DeviceVerificationException failure) {
                if (failure.reason() != DeviceVerificationException.Reason.INVALID_DEVICE_SIGNATURE) {
                    throw failure;
                }
            }
        }
        System.out.println("Kotlin to Video Proof OK: init + 2 media, 3 mutations rejected");
    }
}
