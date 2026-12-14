package io.github.returnaction.fitness.videoproof.device.security;

/** Данные для сохранения после успешной проверки регистрации. */
public record VerifiedDeviceKey(byte[] spki, byte[] fingerprint, AttestationMode mode) {
    public VerifiedDeviceKey {
        spki = spki.clone();
        fingerprint = fingerprint.clone();
    }

    @Override
    public byte[] spki() {
        return spki.clone();
    }

    @Override
    public byte[] fingerprint() {
        return fingerprint.clone();
    }

    @Override
    public String toString() {
        return "VerifiedDeviceKey[mode=" + mode + "]";
    }
}
