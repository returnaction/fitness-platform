package io.github.returnaction.fitness.videoproof.device.security;

import static io.github.returnaction.fitness.videoproof.device.security.DeviceVerificationException.Reason.DEVICE_ATTESTATION_FAILED;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Enumerated;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1OctetString;
import org.bouncycastle.asn1.ASN1Primitive;
import org.bouncycastle.asn1.ASN1Sequence;
import org.bouncycastle.asn1.ASN1Set;
import org.bouncycastle.asn1.ASN1TaggedObject;

/** Проверяет поля схемы https://source.android.com/docs/security/features/keystore/attestation. */
final class AndroidKeyDescription {
    private static final int SOFTWARE = 0;
    private static final int TRUSTED_ENVIRONMENT = 1;
    private static final int STRONG_BOX = 2;
    private static final int APPLICATION_ID = 709;

    private AndroidKeyDescription() {
    }

    /** Сверяет оба уровня защиты, исходные байты challenge и идентификатор приложения. */
    static void verify(byte[] extension, byte[] challenge, AttestationTrust trust) {
        try {
            byte[] encoded = ASN1OctetString.getInstance(extension).getOctets();
            ASN1Sequence description = sequence(encoded, 8);
            ASN1Integer.getInstance(description.getObjectAt(0));
            checkLevel(description.getObjectAt(1), trust.mode());
            ASN1Integer.getInstance(description.getObjectAt(2));
            checkLevel(description.getObjectAt(3), trust.mode());
            if (!Arrays.equals(challenge, ASN1OctetString.getInstance(description.getObjectAt(4)).getOctets())) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
            ASN1OctetString.getInstance(description.getObjectAt(5));
            byte[] software = applicationId(ASN1Sequence.getInstance(description.getObjectAt(6)));
            byte[] hardware = applicationId(ASN1Sequence.getInstance(description.getObjectAt(7)));
            if (software == null || hardware != null) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
            checkApplication(software, trust);
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
    }

    /** Отклоняет BER и неполные структуры до чтения полей по позиции. */
    private static ASN1Sequence sequence(byte[] encoded, int fieldCount) throws IOException {
        if (!(ASN1Primitive.fromByteArray(encoded) instanceof ASN1Sequence sequence)
            || sequence.size() != fieldCount || !Arrays.equals(encoded, sequence.getEncoded(ASN1Encoding.DER))) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
        return sequence;
    }

    /** В LOCAL программная защита также разрешена, неизвестные уровни запрещены в обоих режимах. */
    private static void checkLevel(ASN1Encodable field, AttestationMode mode) {
        ASN1Enumerated level = ASN1Enumerated.getInstance(field);
        if (!level.hasValue(TRUSTED_ENVIRONMENT) && !level.hasValue(STRONG_BOX)
            && !(mode == AttestationMode.LOCAL && level.hasValue(SOFTWARE))) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
    }

    /** Извлекает единственный явный тег приложения из списка авторизаций, если он присутствует. */
    private static byte[] applicationId(ASN1Sequence authorizations) {
        byte[] app = null;
        for (ASN1Encodable field : authorizations) {
            ASN1TaggedObject tag = ASN1TaggedObject.getInstance(field);
            if (!tag.hasContextTag() || !tag.isExplicit()) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
            if (tag.hasContextTag(APPLICATION_ID)) {
                if (app != null) {
                    throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
                }
                app = ASN1OctetString.getInstance(tag, true).getOctets();
            }
        }
        return app;
    }

    /** У приложения свой UID. Соседний пакет с общим UID или неизвестный со-подписант не получают доверия. */
    private static void checkApplication(byte[] encoded, AttestationTrust trust) throws IOException {
        ASN1Sequence application = sequence(encoded, 2);
        ASN1Set packages = ASN1Set.getInstance(application.getObjectAt(0));
        ASN1Set digests = ASN1Set.getInstance(application.getObjectAt(1));
        if (packages.size() != 1 || digests.size() == 0) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
        ASN1Sequence info = ASN1Sequence.getInstance(packages.getObjectAt(0));
        if (info.size() != 2 || !Arrays.equals(trust.packageName().getBytes(StandardCharsets.UTF_8),
            ASN1OctetString.getInstance(info.getObjectAt(0)).getOctets())) {
            throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
        }
        ASN1Integer.getInstance(info.getObjectAt(1));
        for (ASN1Encodable digest : digests) {
            String fingerprint = HexFormat.of().formatHex(ASN1OctetString.getInstance(digest).getOctets());
            if (!trust.signerSha256().contains(fingerprint)) {
                throw new DeviceVerificationException(DEVICE_ATTESTATION_FAILED);
            }
        }
    }
}
