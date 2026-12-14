package io.github.returnaction.fitness.videoproof.device.configuration;

import io.github.returnaction.fitness.videoproof.device.security.AndroidRevocationList;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;

/** Загружает доверие при старте без обращения к сети. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AttestationProperties.class)
class AttestationConfiguration {

    /** Профиль local по умолчанию сам по себе не разрешает послабления. */
    @Bean
    AttestationTrust attestationTrust(AttestationProperties settings, Environment environment)
        throws IOException, GeneralSecurityException {
        String[] active = environment.getActiveProfiles();
        boolean localProfile = List.of(active.length == 0 ? environment.getDefaultProfiles() : active)
            .equals(List.of("local"));
        boolean localMode = settings.mode() == AttestationMode.LOCAL;
        if (settings.isolated() && !localProfile
            || !settings.isolated() && (localMode || !settings.debugSigners().isEmpty())) {
            throw new IllegalStateException("LOCAL and debug signers require an isolated local environment");
        }
        if (!localMode && (!settings.revocationEnabled() || !settings.localRoot().isBlank())) {
            throw new IllegalStateException("STRICT requires Google roots and revocation checks");
        }
        Set<String> signers = new HashSet<>(settings.releaseSigners());
        signers.addAll(settings.debugSigners());
        // До настройки APK локально доступны выдача challenge и подготовка, но ни один APK не пройдёт проверку.
        if (signers.isEmpty() && (!localProfile || settings.isolated())) {
            throw new IllegalStateException("Missing APK signing certificate SHA-256");
        }
        Set<X509Certificate> roots = new HashSet<>();
        try (InputStream input = new ClassPathResource("android-attestation-roots.pem.txt").getInputStream()) {
            loadRoots(input, roots);
        }
        if (!settings.localRoot().isBlank()) {
            try (InputStream input = Files.newInputStream(Path.of(settings.localRoot()))) {
                loadRoots(input, roots);
            }
        }
        return new AttestationTrust(settings.mode(), roots, settings.packageName(), signers, settings.revocationEnabled());
    }

    /** Проверяет каждый серверный набор отдельно, чтобы пустой файл не прошёл незаметно. */
    private static void loadRoots(InputStream input, Set<X509Certificate> roots)
        throws GeneralSecurityException {
        var certificates = CertificateFactory.getInstance("X.509").generateCertificates(input);
        if (certificates.isEmpty()) {
            throw new IllegalStateException("Missing Android attestation roots");
        }
        for (Certificate certificate : certificates) {
            X509Certificate root = (X509Certificate) certificate;
            root.verify(root.getPublicKey());
            roots.add(root);
        }
    }

    @Bean
    AndroidRevocationList androidRevocationList(Clock clock, AttestationProperties settings) {
        return new AndroidRevocationList(clock, settings.timeout());
    }
}
