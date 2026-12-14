package io.github.returnaction.fitness.videoproof.device.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Set;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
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
    void productionUsesBothGoogleRootsAndOnlyReleaseSigner() {
        context.withPropertyValues("spring.profiles.active=production").run(result -> {
            AttestationTrust trust = result.getBean(AttestationTrust.class);
            assertThat(trust.mode()).isEqualTo(AttestationMode.STRICT);
            assertThat(trust.roots()).extracting(root -> root.getPublicKey().getAlgorithm())
                .containsExactlyInAnyOrder("RSA", "EC");
            assertThat(trust.signerSha256()).containsExactly(RELEASE);
            assertThat(trust.revocationEnabled()).isTrue();
            assertThat(trust.toString()).doesNotContain(RELEASE, "CERTIFICATE");
            assertThat(result.getBean(AttestationProperties.class).toString()).doesNotContain(RELEASE);
        });
    }

    @Test
    void defaultLocalProfileAloneDoesNotTrustAnyApk() {
        context.withPropertyValues(PREFIX + "release-signers=").run(result -> {
            AttestationTrust trust = result.getBean(AttestationTrust.class);
            assertThat(trust.mode()).isEqualTo(AttestationMode.STRICT);
            assertThat(trust.signerSha256()).isEmpty();
        });
    }

    @Test
    void isolatedLocalAllowsExplicitDebugAndOfflineMode() {
        context.withPropertyValues(PREFIX + "mode=LOCAL", PREFIX + "isolated=true",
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
    @ValueSource(strings = {"production", "production,local", "local,production", "dev"})
    void rejectsIsolatedSettingsOutsideLocal(String profiles) {
        context.withPropertyValues("spring.profiles.active=" + profiles, PREFIX + "isolated=true",
            PREFIX + "debug-signers=" + DEBUG).run(result -> assertThat(result.getStartupFailure())
                .hasRootCauseMessage("LOCAL and debug signers require an isolated local environment"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mode=LOCAL", "debug-signers=" + DEBUG,
        "revocation-enabled=false", "release-signers=", "release-signers=invalid",
        "mode=", "timeout=0s"})
    void rejectsUnsafeProductionSettings(String setting) {
        context.withPropertyValues("spring.profiles.active=production", PREFIX + setting)
            .run(result -> assertThat(result).hasFailed());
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
            assertThat(result.getStartupFailure()).hasRootCauseMessage("STRICT requires Google roots and revocation checks"));
        configured.withPropertyValues(PREFIX + "mode=LOCAL", PREFIX + "isolated=true").run(result ->
            assertThat(result.getBean(AttestationTrust.class).roots()).hasSize(3).contains(root));
    }

    @Test
    void defaultProfileDoesNotAuthorizeLocalMode() {
        context.withPropertyValues(PREFIX + "mode=LOCAL").run(result -> assertThat(result.getStartupFailure())
            .hasRootCauseMessage("LOCAL and debug signers require an isolated local environment"));
    }

    @Test
    void rejectsSameCertificateInBothLists() {
        context.withPropertyValues(PREFIX + "isolated=true", PREFIX + "debug-signers=" + RELEASE)
            .run(result -> assertThat(result.getStartupFailure()).hasStackTraceContaining("signerSeparationValid"));
    }
}
