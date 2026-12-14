package io.github.returnaction.fitness.videoproof.device.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Код конфликта с сохранённой регистрацией ключа без сведений об устройстве и владельце. */
@Getter
@RequiredArgsConstructor
public class DeviceRegistrationConflictException extends RuntimeException {

    private final String code;
}
