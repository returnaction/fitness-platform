package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.entity.DeviceRegistrationChallengeEntity;
import io.github.returnaction.fitness.videoproof.device.exception.DeviceRegistrationConflictException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.repository.TrustedCaptureDeviceRepository;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegisteredDevice;
import io.github.returnaction.fitness.videoproof.device.security.VerifiedDeviceKey;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Сохраняет устройство и погашает регистрационное значение после проверки ключа. */
@Service
@RequiredArgsConstructor
public class DeviceRegistrationTransactions {

    private final DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    private final TrustedCaptureDeviceRepository trustedCaptureDeviceRepo;
    private final Clock clock;

    /** После ожидания блокировки учитывает погашение другим запросом и актуальный срок. */
    @Transactional
    public DeviceRegistrationResult register(UUID userId, UUID id, byte[] challenge, VerifiedDeviceKey key) {
        DeviceRegistrationChallengeEntity issued = deviceRegistrationChallengeRepo.lockForRegistration(
            id, userId, challenge).orElseThrow(RegistrationChallengeNotFoundException::new);
        if (issued.getDeviceId() != null) {
            RegisteredDevice device = trustedCaptureDeviceRepo.findByIdAndUserId(issued.getDeviceId(), userId)
                .orElseThrow(RegistrationChallengeNotFoundException::new);
            return DeviceRegistrationResult.replay(device, key.fingerprint(), key.mode());
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!now.isBefore(issued.getExpiresAt())) {
            throw new RegistrationChallengeExpiredException();
        }
        UUID deviceId = UUID.randomUUID();
        if (trustedCaptureDeviceRepo.insert(deviceId, userId, key.spki(), key.fingerprint(), key.mode().name(), now) == 0) {
            throw new DeviceRegistrationConflictException("device_key_already_registered");
        }
        issued.consume(deviceId, now);
        return DeviceRegistrationResult.created(deviceId, now);
    }
}
