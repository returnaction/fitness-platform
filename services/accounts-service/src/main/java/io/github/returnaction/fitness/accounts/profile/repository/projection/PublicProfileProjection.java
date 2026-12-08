package io.github.returnaction.fitness.accounts.profile.repository.projection;

import java.util.UUID;

/** Публичные поля одной версии профиля и ключ для сопоставления с запросом. */
public interface PublicProfileProjection {
    UUID getUserId();
    UUID getPublicProfileId();
    String getNickname();
}
