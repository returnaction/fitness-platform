package io.github.returnaction.fitness.videoproof.device.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AttestationConfigurationTest {
    private static final String RELEASE = "ab".repeat(32);
    private static final String DEBUG = "cdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcdcd";
    private static final String PREFIX = "video-proof.attestation.";
    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(AttestationConfiguration.class)
        .withBean(Clock.class, Clock::systemUTC)
        .withPropertyValues("spring.profiles.default=local",
            PREFIX + "mode=STRICT",
            PREFIX + "isolated=false",
            PREFIX + "package-name=io.github.returnaction.fitness.mobile",
            PREFIX + "release-signers=" + RELEASE,
            PREFIX + "debug-signers=",
            PREFIX + "local-root=",
            PREFIX + "revocation-enabled=true",
            PREFIX + "timeout=3s");

    @Test
    void productionUsesPinnedGoogleCertificatesAndOnlyReleaseSigner() {
        context.withPropertyValues("spring.profiles.active=production").run(result -> {
            AttestationTrust trust = result.getBean(AttestationTrust.class);
            assertThat(trust.mode()).isEqualTo(AttestationMode.STRICT);
            // SHA-256 DER опубликованных сертификатов Google, включая действующие выпуски RSA 2019 и 2021.
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            Set<String> fingerprints = new HashSet<>();
            for (var root : trust.roots()) {
                fingerprints.add(HexFormat.of().formatHex(sha256.digest(root.getEncoded())));
            }
            assertThat(fingerprints).containsExactlyInAnyOrder(
                "cedb1cb6dc896ae5ec797348bce9286753c2b38ee71ce0fbe34a9a1248800dfc",
                "6d9db4ce6c5c0b293166d08986e05774a8776ceb525d9e4329520de12ba4bcc0",
                "1ef1a04b8ba58ab94589ac498c8982a783f24ea7307e0159a0c3a73b377d87cc",
                "ab6641178a36e179aa0c1cdddf9a16eb45fa20943e2b8cd7c7c05c26cf8b487a");
            assertThat(trust.signerSha256()).containsExactly(RELEASE);
            assertThat(trust.revocationEnabled()).isTrue();
            assertThat(trust.toString()).doesNotContain(RELEASE, "CERTIFICATE");
            assertThat(result.getBean(AttestationProperties.class).toString()).doesNotContain(RELEASE);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.profiles.default=local", "spring.profiles.active=local", "spring.profiles.active=dev"})
    void unconfiguredDevelopmentEnvironmentDoesNotTrustAnyApk(String profile) {
        context.withPropertyValues(profile, PREFIX + "release-signers=").run(result -> {
            AttestationTrust trust = result.getBean(AttestationTrust.class);
            assertThat(trust.mode()).isEqualTo(AttestationMode.STRICT);
            assertThat(trust.signerSha256()).isEmpty();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.profiles.default=local", "spring.profiles.active=local"})
    void isolatedLocalAllowsExplicitDebugAndOfflineMode(String profile) {
        context.withPropertyValues(profile, PREFIX + "mode=LOCAL", PREFIX + "isolated=true",
            PREFIX + "release-signers=", PREFIX + "debug-signers=" + DEBUG,
            PREFIX + "revocation-enabled=false").run(result -> {
                AttestationTrust trust = result.getBean(AttestationTrust.class);
                assertThat(trust.mode()).isEqualTo(AttestationMode.LOCAL);
                assertThat(trust.signerSha256()).isEqualTo(Set.of(DEBUG));
                assertThat(trust.revocationEnabled()).isFalse();
            });
    }

    @Test
    void strictPhoneTestMayUseDebugOnlyOnIsolatedStand() {
        context.withPropertyValues(PREFIX + "isolated=true", PREFIX + "debug-signers=" + DEBUG)
            .run(result -> {
                AttestationTrust trust = result.getBean(AttestationTrust.class);
                assertThat(trust.mode()).isEqualTo(AttestationMode.STRICT);
                assertThat(trust.revocationEnabled()).isTrue();
                assertThat(trust.signerSha256()).contains(DEBUG);
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"production", "production,local", "local,production", "dev", "local,dev", "local,other"})
    void rejectsIsolatedSettingsOutsideLocal(String profiles) {
        context.withPropertyValues("spring.profiles.active=" + profiles, PREFIX + "isolated=true",
            PREFIX + "debug-signers=" + DEBUG).run(result -> assertThat(result.getStartupFailure())
                .hasRootCauseMessage("Isolation requires the local profile alone"));
    }

    @ParameterizedTest
    @CsvSource({
        "mode=LOCAL, LOCAL requires an isolated environment",
        "debug-signers=" + DEBUG + ", Debug signers require an isolated environment",
        "revocation-enabled=false, STRICT requires revocation checks"
    })
    void rejectsUnsafeProductionSettings(String setting, String reason) {
        context.withPropertyValues("spring.profiles.active=production", PREFIX + setting)
            .run(result -> assertThat(result.getStartupFailure()).hasRootCauseMessage(reason));
    }

    @ParameterizedTest
    @CsvSource({"release-signers=invalid, releaseSigners", "mode=, mode", "timeout=0s, timeout"})
    void rejectsInvalidProperties(String setting, String field) {
        context.withPropertyValues("spring.profiles.active=production", PREFIX + setting)
            .run(result -> assertThat(result.getStartupFailure()).hasStackTraceContaining(field));
    }

    @Test
    void mixedDefaultProfilesCannotEnableIsolation() {
        context.withPropertyValues("spring.profiles.default=local,production", PREFIX + "isolated=true")
            .run(result -> assertThat(result.getStartupFailure())
                .hasRootCauseMessage("Isolation requires the local profile alone"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"production", "dev,production", "local,production", "unknown"})
    void requiresReleaseSignerOutsideDevelopment(String profiles) {
        context.withPropertyValues("spring.profiles.active=" + profiles, PREFIX + "release-signers=")
            .run(result -> assertThat(result.getStartupFailure())
                .hasRootCauseMessage("Missing APK signing certificate SHA-256"));
    }

    @Test
    void rejectsUnresolvedPackagePlaceholder() {
        context.withPropertyValues("spring.profiles.active=production", PREFIX + "package-name=${MISSING_TEST_PACKAGE}")
            .run(result -> assertThat(result.getStartupFailure()).hasStackTraceContaining("packageName"));
    }

    @Test
    void onlyLocalAcceptsAnAdditionalRoot(@TempDir Path directory) throws Exception {
        var keys = KeyPairGenerator.getInstance("EC").generateKeyPair();
        X500Name name = new X500Name("CN=Local test root");
        var builder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE,
            Date.from(Instant.EPOCH), Date.from(Instant.parse("2040-01-01T00:00:00Z")), name, keys.getPublic());
        var root = new JcaX509CertificateConverter().getCertificate(
            builder.build(new JcaContentSignerBuilder("SHA256withECDSA").build(keys.getPrivate())));
        Path file = Files.write(directory.resolve("root.der"), root.getEncoded());
        var configured = context.withPropertyValues(PREFIX + "local-root=" + file);
        configured.withPropertyValues("spring.profiles.active=production").run(result ->
            assertThat(result.getStartupFailure()).hasRootCauseMessage("STRICT does not allow local roots"));
        configured.withPropertyValues(PREFIX + "mode=LOCAL", PREFIX + "isolated=true").run(result ->
            assertThat(result.getBean(AttestationTrust.class).roots()).hasSize(5).contains(root));
    }

    @Test
    void defaultProfileDoesNotAuthorizeLocalMode() {
        context.withPropertyValues(PREFIX + "mode=LOCAL").run(result -> assertThat(result.getStartupFailure())
            .hasRootCauseMessage("LOCAL requires an isolated environment"));
    }

    @Test
    void rejectsSameCertificateInBothLists() {
        context.withPropertyValues(PREFIX + "isolated=true", PREFIX + "debug-signers=" + RELEASE)
            .run(result -> assertThat(result.getStartupFailure()).hasStackTraceContaining("signerSeparationValid"));
    }
}
