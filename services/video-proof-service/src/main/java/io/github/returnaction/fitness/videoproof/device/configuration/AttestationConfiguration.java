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
        validateEnvironment(settings, environment);
        Set<String> signers = new HashSet<>(settings.releaseSigners());
        signers.addAll(settings.debugSigners());
        return new AttestationTrust(settings.mode(), trustedRoots(settings.localRoot()), settings.packageName(),
            signers, settings.revocationEnabled());
    }

    private static void validateEnvironment(AttestationProperties settings, Environment environment) {
        if (settings.isolated() && !hasSingleProfile(environment, "local")) {
            throw new IllegalStateException("Isolation requires the local profile alone");
        }
        if (!settings.isolated() && !settings.debugSigners().isEmpty()) {
            throw new IllegalStateException("Debug signers require an isolated environment");
        }
        if (settings.mode() == AttestationMode.LOCAL && !settings.isolated()) {
            throw new IllegalStateException("LOCAL requires an isolated environment");
        }
        if (settings.mode() == AttestationMode.STRICT) {
            validateStrictSettings(settings);
        }

        // Пока APK не настроен, на local и dev работают только сценарии без регистрации устройства.
        boolean allowEmpty = !settings.isolated() && hasSingleProfile(environment, "local", "dev");
        if (!allowEmpty && settings.releaseSigners().isEmpty() && settings.debugSigners().isEmpty()) {
            throw new IllegalStateException("Missing APK signing certificate SHA-256");
        }
    }

    /** Spring выбирает профиль. Смешанная конфигурация не даёт разрешений отдельного стенда. */
    private static boolean hasSingleProfile(Environment environment, String... allowed) {
        int active = environment.getActiveProfiles().length;
        int count = active == 0 ? environment.getDefaultProfiles().length : active;
        return count == 1 && environment.matchesProfiles(allowed);
    }

    private static void validateStrictSettings(AttestationProperties settings) {
        if (!settings.revocationEnabled()) {
            throw new IllegalStateException("STRICT requires revocation checks");
        }
        if (!settings.localRoot().isBlank()) {
            throw new IllegalStateException("STRICT does not allow local roots");
        }
    }

    private static Set<X509Certificate> trustedRoots(String localRoot) throws IOException, GeneralSecurityException {
        Set<X509Certificate> roots = new HashSet<>();
        try (InputStream input = new ClassPathResource("android-attestation-roots.pem.txt").getInputStream()) {
            loadRoots(input, roots);
        }
        if (!localRoot.isBlank()) {
            try (InputStream input = Files.newInputStream(Path.of(localRoot))) {
                loadRoots(input, roots);
            }
        }
        return roots;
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
