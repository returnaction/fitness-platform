package io.github.returnaction.fitness.videoproof.device.repository.projection;

import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import java.time.Instant;
import java.util.UUID;

/** Поля для подтверждения регистрации, уже отобранной по владельцу и ссылке из challenge. */
public interface RegisteredDevice {
    UUID getId();

    byte[] getPublicKey();

    byte[] getKeyFingerprint();

    CaptureDeviceStatus getStatus();

    AttestationMode getAttestationMode();

    Instant getCreatedAt();
}
