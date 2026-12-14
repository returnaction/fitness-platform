package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceResponse;
import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import io.github.returnaction.fitness.videoproof.device.exception.DeviceRegistrationConflictException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegisteredDevice;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

/** Отличает новую регистрацию от подтверждённого повтора, включая гонку за одно значение. */
public record DeviceRegistrationResult(RegisterDeviceResponse response, boolean created) {

    /** Возвращает данные, записанные при регистрации. */
    static DeviceRegistrationResult created(UUID deviceId, Instant registeredAt) {
        RegisterDeviceResponse response = new RegisterDeviceResponse(deviceId, CaptureDeviceStatus.ACTIVE, registeredAt);
        return new DeviceRegistrationResult(response, true);
    }

    /** Подтверждает прежний результат только для того же действующего ключа и совместимого режима. */
    public static DeviceRegistrationResult replay(RegisteredDevice device, byte[] fingerprint,
                                                  AttestationMode mode) {
        if (!Arrays.equals(device.getKeyFingerprint(), fingerprint)) {
            throw new RegistrationChallengeConsumedException();
        }
        if (device.getStatus() == CaptureDeviceStatus.REVOKED) {
            throw new DeviceRegistrationConflictException("device_revoked");
        }
        if (mode == AttestationMode.STRICT && device.getAttestationMode() == AttestationMode.LOCAL) {
            throw new DeviceRegistrationConflictException("device_registration_required");
        }
        RegisterDeviceResponse response = new RegisterDeviceResponse(
            device.getId(), device.getStatus(), device.getCreatedAt());
        return new DeviceRegistrationResult(response, false);
    }
}
