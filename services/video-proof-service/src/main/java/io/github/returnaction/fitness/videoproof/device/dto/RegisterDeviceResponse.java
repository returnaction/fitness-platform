package io.github.returnaction.fitness.videoproof.device.dto;

import io.github.returnaction.fitness.videoproof.device.entity.CaptureDeviceStatus;
import java.time.Instant;
import java.util.UUID;

/** Сохранённая регистрация с исходным временем создания, в том числе при повторе. */
public record RegisterDeviceResponse(UUID deviceId, CaptureDeviceStatus status, Instant registeredAt) {

    /** Скрывает содержимое ответа при журналировании. */
    @Override
    public String toString() {
        return "RegisterDeviceResponse[redacted]";
    }
}
