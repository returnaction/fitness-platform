package io.github.returnaction.fitness.videoproof.upload.storage;

import java.time.Instant;
import java.util.Map;

/** Одноразовое создание объекта с заданными размером, типом и контрольной суммой. */
public record SignedUpload(int partNumber, String url, Instant expiresAt, Map<String, String> requiredHeaders) {
    public SignedUpload {
        requiredHeaders = Map.copyOf(requiredHeaders);
    }

    @Override
    public String toString() {
        return "SignedUpload[partNumber=" + partNumber + ", expiresAt=" + expiresAt + "]";
    }
}
