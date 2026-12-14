package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceRequest;
import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceResponse;
import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import io.github.returnaction.fitness.videoproof.device.exception.DeviceRegistrationConflictException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.repository.TrustedCaptureDeviceRepository;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegisteredDevice;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationAttempt;
import io.github.returnaction.fitness.videoproof.device.security.AndroidKeyAttestationVerifier;
import io.github.returnaction.fitness.videoproof.device.security.AttestationMode;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import io.github.returnaction.fitness.videoproof.device.security.VerifiedDeviceKey;
import java.util.Arrays;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Подтверждает уже сохранённую регистрацию без повторной аттестации ключа. */
@Component
@RequiredArgsConstructor
class DeviceRegistrationReplay {

    private final TrustedCaptureDeviceRepository trustedCaptureDeviceRepo;
    private final AndroidKeyAttestationVerifier androidKeyAttestationVerifier;
    private final AttestationTrust attestationTrust;

    /** При потере ответа клиент подтверждает владение ключом даже после истечения challenge. */
    DeviceRegistrationResult confirm(UUID userId, RegisterDeviceRequest request, RegistrationAttempt attempt) {
        RegisteredDevice device = findDevice(userId, attempt.getDeviceId());
        byte[] fingerprint = androidKeyAttestationVerifier.verifyReplay(request.registrationChallengeId(),
            attempt.getChallenge(), request.decodedChain(), request.decodedSignature(), device.getPublicKey());
        return confirm(device, fingerprint, attestationTrust.mode());
    }

    /** Другой запрос успел сохранить устройство, пока мы проверяли ключ или ждали блокировку. */
    DeviceRegistrationResult confirmVerified(UUID userId, UUID deviceId, VerifiedDeviceKey key) {
        return confirm(findDevice(userId, deviceId), key.fingerprint(), key.mode());
    }

    private RegisteredDevice findDevice(UUID userId, UUID deviceId) {
        return trustedCaptureDeviceRepo.findByIdAndUserId(deviceId, userId)
            .orElseThrow(RegistrationChallengeNotFoundException::new);
    }

    private DeviceRegistrationResult confirm(RegisteredDevice device, byte[] fingerprint, AttestationMode mode) {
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
