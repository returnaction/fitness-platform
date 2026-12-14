package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.INVALID_REQUEST;
import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.SERVICE_UNAVAILABLE;

import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.ASN1Sequence;
import org.springframework.stereotype.Component;

/** Проверяет происхождение ключа Android и владение им до транзакции регистрации. */
@Component
@RequiredArgsConstructor
public class AndroidKeyAttestationVerifier {

    private static final String KEY_DESCRIPTION = "1.3.6.1.4.1.11129.2.1.17";
    private static final String PROVISIONING_INFO = "1.3.6.1.4.1.11129.2.1.30";

    private final AttestationTrust trust;
    private final DeviceSignatureVerifier signatures;
    private final AndroidRevocationList revocations;
    private final Clock clock;

    /** Принимает исходный challenge сервера и декодированные поля запроса. Может обратиться к списку отзыва. */
    public VerifiedDeviceKey verifyRegistration(UUID id, byte[] challenge, List<byte[]> chain, byte[] signature) {
        List<X509Certificate> certificates = validateChain(chain);
        PublicKey key = certificates.getFirst().getPublicKey();
        AndroidKeyDescription.verify(attestation(certificates.reversed(), key), challenge, trust);
        byte[] fingerprint = signatures.verifyRegistration(id, challenge, key, signature);
        if (trust.revocationEnabled()) {
            revocations.check(certificates);
        }
        return new VerifiedDeviceKey(key.getEncoded(), fingerprint, trust.mode());
    }

    /** При повторе подтверждает владение сохранённым ключом без повторной аттестации и запроса отзыва. */
    public byte[] verifyReplay(UUID id, byte[] challenge, List<byte[]> chain, byte[] signature, byte[] registeredSpki) {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            PublicKey key = decodeChain(factory, chain).getFirst().getPublicKey();
            if (!Arrays.equals(registeredSpki, key.getEncoded())) {
                throw new RegistrationChallengeConsumedException();
            }
            return signatures.verifyRegistration(id, challenge, key, signature);
        } catch (CertificateException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        }
    }

    /** Проверяет путь в присланном порядке. PKIX не проверяет срок самого якоря доверия. */
    private List<X509Certificate> validateChain(List<byte[]> chain) {
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            List<X509Certificate> certificates = decodeChain(factory, chain);
            X509Certificate root = certificates.getLast();
            if (!trust.roots().contains(root) || new HashSet<>(certificates).size() != certificates.size()) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
            Date now = Date.from(clock.instant());
            root.checkValidity(now);
            PKIXParameters parameters = new PKIXParameters(Set.of(new TrustAnchor(root, null)));
            parameters.setDate(now);
            // Для Android применяется единый список Google, без OCSP/CRL по адресам из сертификатов.
            parameters.setRevocationEnabled(false);
            CertPath path = factory.generateCertPath(certificates.subList(0, certificates.size() - 1));
            CertPathValidator.getInstance("PKIX").validate(path, parameters);
            return certificates;
        } catch (NoSuchAlgorithmException failure) {
            throw new DeviceVerificationException(SERVICE_UNAVAILABLE);
        } catch (GeneralSecurityException failure) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
    }

    /** Разбирает каждый сертификат, в том числе при повторе с уже известным ключом. */
    private static List<X509Certificate> decodeChain(CertificateFactory factory, List<byte[]> chain) {
        List<X509Certificate> certificates = new ArrayList<>(chain.size());
        for (byte[] encoded : chain) {
            certificates.add(decode(factory, encoded));
        }
        return certificates;
    }

    /** CertificateFactory также принимает PEM и поток из нескольких сертификатов. Здесь нужен ровно один DER. */
    private static X509Certificate decode(CertificateFactory factory, byte[] encoded) {
        try {
            ASN1Primitive object = ASN1Primitive.fromByteArray(encoded);
            if (!(object instanceof ASN1Sequence) || !Arrays.equals(object.getEncoded(ASN1Encoding.DER), encoded)) {
                throw new DeviceVerificationException(INVALID_REQUEST);
            }
            return (X509Certificate) factory.generateCertificate(new ByteArrayInputStream(encoded));
        } catch (CertificateException | IOException | IllegalArgumentException | IllegalStateException failure) {
            throw new DeviceVerificationException(INVALID_REQUEST);
        }
    }

    /** Выбирает ближайшую к корню аттестацию. Продление пути не должно подменить ключ или его свойства. */
    private static byte[] attestation(List<X509Certificate> fromRoot, PublicKey key) {
        int provisioning = -1;
        int description = -1;
        for (int i = 0; i < fromRoot.size(); i++) {
            X509Certificate certificate = fromRoot.get(i);
            if (provisioning < 0 && certificate.getExtensionValue(PROVISIONING_INFO) != null) {
                provisioning = i;
            }
            if (description < 0 && certificate.getExtensionValue(KEY_DESCRIPTION) != null) {
                description = i;
            }
        }
        if (description < 0 || (provisioning >= 0 && description != provisioning + 1)) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
        X509Certificate attested = fromRoot.get(description);
        if (!Arrays.equals(attested.getPublicKey().getEncoded(), key.getEncoded())) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
        return attested.getExtensionValue(KEY_DESCRIPTION);
    }
}
