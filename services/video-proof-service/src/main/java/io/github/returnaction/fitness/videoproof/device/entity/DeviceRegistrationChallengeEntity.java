package io.github.returnaction.fitness.videoproof.device.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Хранит выданные байты и результат их погашения без загрузки устройства. */
@Entity
@Table(name = "device_registration_challenges")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DeviceRegistrationChallengeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    @Getter
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private UUID idempotencyKey;

    @Column(name = "challenge", nullable = false, updatable = false)
    private byte[] challenge;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    @Getter
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "device_id")
    @Getter
    private UUID deviceId;

    /** Создаёт непогашенное значение для одной команды игрока. */
    public DeviceRegistrationChallengeEntity(UUID userId, UUID idempotencyKey, byte[] challenge,
                                             Instant createdAt, Instant expiresAt) {
        this.userId = userId;
        this.idempotencyKey = idempotencyKey;
        this.challenge = challenge.clone();
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /** Связывает проверенное устройство и момент погашения одной записью. */
    public void consume(UUID deviceId, Instant consumedAt) {
        this.deviceId = deviceId;
        this.consumedAt = consumedAt;
    }
}
