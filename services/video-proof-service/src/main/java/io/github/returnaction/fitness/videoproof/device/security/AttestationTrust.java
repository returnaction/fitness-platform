package io.github.returnaction.fitness.videoproof.device.security;

import java.security.cert.X509Certificate;
import java.util.Set;

/** Доверие конкретного окружения, общее для всех проверок на экземпляре. */
public record AttestationTrust(AttestationMode mode, Set<X509Certificate> roots, String packageName,
                               Set<String> signerSha256, boolean revocationEnabled) {
    public AttestationTrust {
        roots = Set.copyOf(roots);
        signerSha256 = Set.copyOf(signerSha256);
    }

    @Override
    public String toString() {
        return "AttestationTrust[mode=" + mode + "]";
    }
}
