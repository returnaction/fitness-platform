package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_DEVICE_SIGNATURE;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.SERVICE_UNAVAILABLE;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.interfaces.ECPublicKey;
import java.util.UUID;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.stereotype.Component;

/** Проверяет доказательство владения ключом P-256 по правилам подписей TVP1. */
@Component
public class DeviceSignatureVerifier {
    private static final byte[] REGISTRATION_PREFIX =
        "VIDEO_PROOF_DEVICE_REGISTRATION_V1".getBytes(StandardCharsets.US_ASCII);
    // SEQUENCE из двух INTEGER по 32 байта с возможным нулевым байтом знака и заголовками DER.
    private static final int MAX_SIGNATURE_BYTES = 2 + 2 * (2 + 33);
    // BC требует канонический DER, включая знак r и s. Глобальный список провайдеров JVM не меняем.
    private static final Provider PROVIDER = new BouncyCastleProvider();

    /** Проверяет подпись исходного серверного challenge и возвращает SHA-256 от DER SPKI ключа. */
    public byte[] verifyRegistration(UUID id, byte[] challenge, PublicKey key, byte[] signature) {
        try {
            byte[] fingerprint = MessageDigest.getInstance("SHA-256").digest(key.getEncoded());
            verify(key, registrationBytes(id, challenge, fingerprint), signature);
            return fingerprint;
        } catch (NoSuchAlgorithmException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        }
    }

    /** Кодирует операцию 3 TVP1 с UUID в сетевом порядке и без промежуточного хеширования. */
    static byte[] registrationBytes(UUID id, byte[] challenge, byte[] fingerprint) {
        return ByteBuffer.allocate(REGISTRATION_PREFIX.length + 2 * Long.BYTES + challenge.length + fingerprint.length)
            .put(REGISTRATION_PREFIX)
            .putLong(id.getMostSignificantBits())
            .putLong(id.getLeastSignificantBits())
            .put(challenge)
            .put(fingerprint)
            .array();
    }

    /** Проверяет DER-подпись готового сообщения TVP1, отклоняет ключи иных типов и кривых. */
    public void verify(PublicKey key, byte[] message, byte[] signature) {
        if (!(key instanceof ECPublicKey)
            || !X9ObjectIdentifiers.prime256v1.equals(
                SubjectPublicKeyInfo.getInstance(key.getEncoded()).getAlgorithm().getParameters())) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
        if (signature.length > MAX_SIGNATURE_BYTES) {
            throw new DeviceVerificationException(INVALID_DEVICE_SIGNATURE);
        }
        Signature verifier = verifierFor(key);
        try {
            verifier.update(message);
            if (!verifier.verify(signature)) {
                throw new DeviceVerificationException(INVALID_DEVICE_SIGNATURE);
            }
        } catch (SignatureException failure) {
            throw new DeviceVerificationException(INVALID_DEVICE_SIGNATURE);
        }
    }

    /** Создаёт проверку на один запрос. BC отклоняет точку вне кривой через IllegalArgumentException. */
    private Signature verifierFor(PublicKey key) {
        try {
            Signature verifier = Signature.getInstance("SHA256withECDSA", PROVIDER);
            verifier.initVerify(key);
            return verifier;
        } catch (InvalidKeyException | IllegalArgumentException failure) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        } catch (NoSuchAlgorithmException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        }
    }
}
