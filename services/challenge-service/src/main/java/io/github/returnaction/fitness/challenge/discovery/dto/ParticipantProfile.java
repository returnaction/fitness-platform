package io.github.returnaction.fitness.challenge.discovery.dto;

import java.util.UUID;

/** Профиль из Accounts. По внутреннему userId Challenge определяет создателя при сборке карточки. */
public record ParticipantProfile(UUID userId, UUID publicProfileId, String nickname) {
}
