package io.github.returnaction.fitness.videoproof.device.entity;

import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** Сохранённые данные устройства для подтверждения регистрации без повторной аттестации. */
@Entity
@Table(name = "trusted_capture_devices")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TrustedCaptureDeviceEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "public_key", nullable = false, updatable = false)
    private byte[] publicKey;

    @Column(name = "key_fingerprint", nullable = false, unique = true, updatable = false)
    private byte[] keyFingerprint;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private CaptureDeviceStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "attestation_mode", nullable = false, length = 16, updatable = false)
    private AttestationMode attestationMode;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
