package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceRequest;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationAttempt;
import io.github.returnaction.fitness.videoproof.device.security.AndroidKeyAttestationVerifier;
import io.github.returnaction.fitness.videoproof.device.security.VerifiedDeviceKey;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Проверяет ответ Android и передаёт проверенный ключ на сохранение. */
@Service
@RequiredArgsConstructor
public class DeviceRegistrationService {

    private final DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    private final DeviceRegistrationRateLimiter deviceRegistrationRateLimiter;
    private final AndroidKeyAttestationVerifier androidKeyAttestationVerifier;
    private final DeviceRegistrationReplay replay;
    private final DeviceRegistrationTransactions deviceRegistrationTransactions;
    private final Clock clock;

    /** Проверяет ключ вне транзакции и возвращает результат после фиксации регистрации. */
    public DeviceRegistrationResult registerDevice(UUID userId, RegisterDeviceRequest request) {
        deviceRegistrationRateLimiter.acquire(userId);
        UUID id = request.registrationChallengeId();
        RegistrationAttempt attempt = deviceRegistrationChallengeRepo.findForRegistration(id, userId)
            .orElseThrow(RegistrationChallengeNotFoundException::new);
        if (attempt.getDeviceId() != null) {
            return replay.confirm(userId, request, attempt);
        }
        if (!clock.instant().isBefore(attempt.getExpiresAt())) {
            throw new RegistrationChallengeExpiredException();
        }

        byte[] challenge = attempt.getChallenge();
        VerifiedDeviceKey key = androidKeyAttestationVerifier.verifyRegistration(
            id, challenge, request.decodedChain(), request.decodedSignature());
        return deviceRegistrationTransactions.register(userId, id, challenge, key);
    }
}
