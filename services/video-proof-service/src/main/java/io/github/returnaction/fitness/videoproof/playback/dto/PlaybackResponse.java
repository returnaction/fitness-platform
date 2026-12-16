package io.github.returnaction.fitness.videoproof.playback.dto;

import java.time.Instant;

/** Краткосрочная ссылка на точную версию MP4, включая фактический срок подписи SigV4. */
public record PlaybackResponse(String url, Instant expiresAt) {
    /** Не раскрывает подписанный URL при диагностике. */
    @Override
    public String toString() {
        return "PlaybackResponse[expiresAt=" + expiresAt + "]";
    }
}
