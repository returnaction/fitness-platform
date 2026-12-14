package io.github.returnaction.fitness.videoproof.device.service;

import io.github.returnaction.fitness.videoproof.device.dto.RegisterDeviceResponse;

/** Отличает новую регистрацию от подтверждённого повтора. */
public record DeviceRegistrationResult(RegisterDeviceResponse response, boolean created) {
}
