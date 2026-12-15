package io.github.returnaction.fitness.videoproof.processing.service;

/** Проверенная чтением версия MP4 и SHA-256 в нижнем шестнадцатеричном регистре. */
public record PlaybackAsset(String objectKey, String objectVersion, long sizeBytes, String sha256, long durationMs) {
    @Override
    public String toString() {
        return "PlaybackAsset[sizeBytes=" + sizeBytes + ", durationMs=" + durationMs + "]";
    }
}
