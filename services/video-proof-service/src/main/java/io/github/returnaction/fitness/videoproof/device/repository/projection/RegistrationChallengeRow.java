package io.github.returnaction.fitness.videoproof.device.repository.projection;

import java.time.Instant;
import java.util.UUID;

/** Квота игрока и данные прежней выдачи, если ключ уже встречался. */
public interface RegistrationChallengeRow {

    long getRequestCount();

    Instant getOldestRequestAt();

    UUID getId();

    byte[] getChallenge();

    Instant getExpiresAt();

    Instant getConsumedAt();
}
