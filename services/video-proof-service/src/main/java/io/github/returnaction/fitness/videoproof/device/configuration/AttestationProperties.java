package io.github.returnaction.fitness.videoproof.device.configuration;

import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.Collections;
import java.util.Set;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Списки SHA-256 сертификатов выпуска и отладки поступают из разных настроек. */
@Validated
@ConfigurationProperties("video-proof.attestation")
public record AttestationProperties(
    @NotNull AttestationMode mode,
    @NotNull Boolean isolated,
    @NotNull @Pattern(regexp = "[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+") String packageName,
    Set<@Pattern(regexp = "[0-9a-f]{64}") String> releaseSigners,
    Set<@Pattern(regexp = "[0-9a-f]{64}") String> debugSigners,
    @NotNull String localRoot,
    @NotNull Boolean revocationEnabled,
    @NotNull @DurationMin(millis = 1) Duration timeout
) {
    public AttestationProperties {
        releaseSigners = releaseSigners == null ? Set.of() : Set.copyOf(releaseSigners);
        debugSigners = debugSigners == null ? Set.of() : Set.copyOf(debugSigners);
    }

    /** Не допускает одновременного объявления одного сертификата отладочным и боевым. */
    @AssertTrue
    public boolean isSignerSeparationValid() {
        return Collections.disjoint(releaseSigners, debugSigners);
    }

    @Override
    public String toString() {
        return "AttestationProperties[mode=" + mode + "]";
    }
}
