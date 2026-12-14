package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.dto.RegistrationChallengeResponse;

/** Отличает новую выдачу от повтора с тем же содержимым ответа. */
public record RegistrationChallengeResult(RegistrationChallengeResponse response, boolean created) {
}
