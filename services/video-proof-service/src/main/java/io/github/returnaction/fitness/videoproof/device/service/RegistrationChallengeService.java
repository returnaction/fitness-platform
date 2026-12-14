package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.configuration.DeviceRegistrationProperties;
import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;
import io.github.returnaction.fitness.videoproof.device.entity.DeviceRegistrationChallengeEntity;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeConsumedException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationChallengeExpiredException;
import io.github.returnaction.fitness.videoproof.device.exception.RegistrationRateLimitExceededException;
import io.github.returnaction.fitness.videoproof.device.repository.DeviceRegistrationChallengeRepository;
import io.github.returnaction.fitness.videoproof.device.repository.projection.RegistrationChallengeRow;
import io.github.returnaction.fitness.videoproof.device.security.RegistrationChallengeGenerator;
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

/** Выдаёт одноразовое значение перед созданием ключа Android. */
@Service
@RequiredArgsConstructor
public class RegistrationChallengeService {

    private static final Duration WINDOW = Duration.ofHours(1);
    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();

    private final DeviceRegistrationChallengeRepository deviceRegistrationChallengeRepo;
    private final DeviceRegistrationProperties deviceRegistrationProperties;
    private final RegistrationChallengeGenerator registrationChallengeGenerator;
    private final Clock clock;

    /** После блокировки игрока проверяет повтор до применения общей для его устройств квоты. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RegistrationChallengeResult issue(UUID userId, UUID idempotencyKey) {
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
            Instant availableAt = row.getOldestRequestAt().plus(WINDOW);
            throw new RegistrationRateLimitExceededException(Duration.between(now, availableAt));
        }

        byte[] challenge = registrationChallengeGenerator.generate();
        Instant expiresAt = now.plus(deviceRegistrationProperties.challengeTtl());
        DeviceRegistrationChallengeEntity issued = deviceRegistrationChallengeRepo.save(
            new DeviceRegistrationChallengeEntity(userId, idempotencyKey, challenge, now, expiresAt));
        return new RegistrationChallengeResult(response(issued.getId(), challenge, expiresAt), true);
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
        return new RegistrationChallengeResult(response(row.getId(), row.getChallenge(), row.getExpiresAt()), false);
    }

    private RegistrationChallengeResponse response(UUID id, byte[] challenge, Instant expiresAt) {
        return new RegistrationChallengeResponse(id, BASE64_URL.encodeToString(challenge), expiresAt);
    }
}
