package io.github.returnaction.fitness.videoproof.device.security;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.HexFormat;
import java.util.UUID;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1Enumerated;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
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

/** Создаёт синтетические сертификаты и подписи для тестов проверки и регистрации. */
final class SyntheticAndroidKeys {
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-04-10T12:00:00Z"), ZoneOffset.UTC);
    static final String PACKAGE = "io.github.returnaction.fitness.mobile";
    static final String SIGNER = "ab".repeat(32);
    static final ASN1ObjectIdentifier DESCRIPTION = new ASN1ObjectIdentifier("1.3.6.1.4.1.11129.2.1.17");

    private SyntheticAndroidKeys() {
    }

    static KeyPair key() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        return generator.generateKeyPair();
    }

    static byte[] sha256(KeyPair key) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(key.getPublic().getEncoded());
    }

    static byte[] sign(KeyPair key, UUID id, byte[] challenge, byte[] fingerprint) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(key.getPrivate());
        signer.update(DeviceSignatureVerifier.registrationBytes(id, challenge, fingerprint));
        return signer.sign();
    }

    static JcaX509v3CertificateBuilder certificate(String issuer, String name, KeyPair subject, int serial)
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

    static X509Certificate issue(X509v3CertificateBuilder builder, KeyPair issuer) throws Exception {
        return new JcaX509CertificateConverter().getCertificate(
            builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(issuer.getPrivate())));
    }

    static byte[] description(int attestation, int keymaster, byte[] challenge, String name, String signer)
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
