package io.github.returnaction.fitness.videoproof.device.security;

/** Без исходных сертификатов и сообщений криптопровайдера. */
public class DeviceVerificationException extends RuntimeException {
    public enum Reason {
        INVALID_REQUEST, DEVICE_ATTESTATION_FAILED, INVALID_DEVICE_SIGNATURE,
        ATTESTATION_UNAVAILABLE, SERVICE_UNAVAILABLE
    }

    private final Reason reason;

    public DeviceVerificationException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
