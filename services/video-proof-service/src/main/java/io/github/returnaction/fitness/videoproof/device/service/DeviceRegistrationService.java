package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceRequest;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.entity.DeviceRegistrationChallengeEntity;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeNotFoundException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.repository.TrustedCaptureDeviceRepository;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegisteredDevice;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationAttempt;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationChallengeRow;
import io.github.returnaction.fitness.videoproof.device.security.AndroidKeyAttestationVerifier;
import io.github.returnaction.fitness.videoproof.device.security.AttestationTrust;
import io.github.returnaction.fitness.videoproof.device.security.RegistrationChallengeGenerator;
import io.github.returnaction.fitness.videoproof.device.security.VerifiedDeviceKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Выдаёт одноразовое значение и регистрирует ключ устройства игрока. */
@Service
@RequiredArgsConstructor
public class DeviceRegistrationService {

    private static final Duration WINDOW = Duration.ofHours(1);
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    private final DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    private final TrustedCaptureDeviceRepository trustedCaptureDeviceRepo;
    private final DeviceRegistrationProperties deviceRegistrationProperties;
    private final RegistrationChallengeGenerator registrationChallengeGenerator;
    private final DeviceRegistrationRateLimiter deviceRegistrationRateLimiter;
    private final AndroidKeyAttestationVerifier androidKeyAttestationVerifier;
    private final AttestationTrust attestationTrust;
    private final DeviceRegistrationTransactions deviceRegistrationTransactions;
    private final Clock clock;

    /** Проверяет ключ вне транзакции и возвращает результат после фиксации регистрации. */
    public DeviceRegistrationResult registerDevice(UUID userId, RegisterDeviceRequest request) {
        deviceRegistrationRateLimiter.acquire(userId);
        UUID id = request.registrationChallengeId();
        RegistrationAttempt attempt = deviceRegistrationChallengeRepo.findForRegistration(id, userId)
            .orElseThrow(RegistrationChallengeNotFoundException::new);
        if (attempt.getDeviceId() != null) {
            return replayRegistration(userId, request, attempt);
        }
        if (!clock.instant().isBefore(attempt.getExpiresAt())) {
            throw new RegistrationChallengeExpiredException();
        }

        byte[] challenge = attempt.getChallenge();
        VerifiedDeviceKey key = androidKeyAttestationVerifier.verifyRegistration(
            id, challenge, request.decodedChain(), request.decodedSignature());
        return deviceRegistrationTransactions.register(userId, id, challenge, key);
    }

    /** Позволяет восстановить потерянный ответ после истечения срока уже погашенного значения. */
    private DeviceRegistrationResult replayRegistration(UUID userId, RegisterDeviceRequest request,
                                                        RegistrationAttempt attempt) {
        RegisteredDevice device = trustedCaptureDeviceRepo.findByIdAndUserId(attempt.getDeviceId(), userId)
            .orElseThrow(RegistrationChallengeNotFoundException::new);
        byte[] fingerprint = androidKeyAttestationVerifier.verifyReplay(request.registrationChallengeId(),
            attempt.getChallenge(), request.decodedChain(), request.decodedSignature(), device.getPublicKey());
        return DeviceRegistrationResult.replay(device, fingerprint, attestationTrust.mode());
    }

    /** После блокировки игрока проверяет повтор до применения общей для его устройств квоты. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RegistrationChallengeResult issueRegistrationChallenge(UUID userId, UUID idempotencyKey) {
        // Для advisory lock нужен общий для всех экземпляров 64-битный ключ игрока.
        long lockKey = userId.getMostSignificantBits() ^ userId.getLeastSignificantBits();
        deviceRegistrationChallengeRepo.lockPlayer(lockKey);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int limit = deviceRegistrationProperties.maxRequestsPerHour();
        RegistrationChallengeRow row = deviceRegistrationChallengeRepo.findChallengeAndQuota(
            userId, idempotencyKey, now.minus(WINDOW), limit);
        if (row.getId() != null) {
            return replay(row);
        }
        if (row.getRequestCount() >= limit) {
            Duration wait = Duration.between(now, row.getOldestRequestAt().plus(WINDOW));
            throw new RegistrationRateLimitExceededException(Math.ceilDiv(wait.toNanos(), 1_000_000_000L));
        }

        byte[] challenge = registrationChallengeGenerator.generate();
        Instant expiresAt = now.plus(deviceRegistrationProperties.challengeTtl());
        DeviceRegistrationChallengeEntity issued = deviceRegistrationChallengeRepo.save(
            new DeviceRegistrationChallengeEntity(userId, idempotencyKey, challenge, now, expiresAt));
        return new RegistrationChallengeResult(
            new RegistrationChallengeResponse(issued.getId(), BASE64_URL.encodeToString(challenge), expiresAt), true);
    }

    /** Погашение имеет приоритет над истечением срока до удаления строки. */
    private RegistrationChallengeResult replay(RegistrationChallengeRow row) {
        if (row.getConsumedAt() != null) {
            throw new RegistrationChallengeConsumedException();
        }
        // Пока FOR SHARE ждал завершения регистрации, срок мог истечь.
        if (!clock.instant().isBefore(row.getExpiresAt())) {
            throw new RegistrationChallengeExpiredException();
        }
        return new RegistrationChallengeResult(
            new RegistrationChallengeResponse(row.getId(), BASE64_URL.encodeToString(row.getChallenge()),
                row.getExpiresAt()), false);
    }
}
