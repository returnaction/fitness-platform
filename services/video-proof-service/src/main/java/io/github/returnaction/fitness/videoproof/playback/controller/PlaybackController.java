package io.github.returnaction.fitness.videoproof.playback.controller;

import io.github.returnaction.fitness.videoproof.playback.dto.PlaybackResponse;
import io.github.returnaction.fitness.videoproof.playback.service.PlaybackService;
import io.github.returnaction.fitness.videoproof.shared.web.RequestIdFilter;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.annotation.CurrentSecurityContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Выдаёт модератору ограниченный по времени доступ к видео открытой карточки. */
@RestController
@RequiredArgsConstructor
public class PlaybackController {
    private final PlaybackService playbackService;

    /** Пользователь и сессия берутся только из доверенного контекста Gateway. */
    @GetMapping("/api/v1/video-proof/assets/{assetId}/playback")
    public PlaybackResponse playback(
        @AuthenticationPrincipal UUID userId,
        @CurrentSecurityContext(expression = "authentication.details") UUID sessionId,
        @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) String requestId,
        @PathVariable UUID assetId,
        @RequestParam UUID caseId,
        @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadlineMillis) {

        return playbackService.issue(userId, sessionId, requestId, assetId, caseId, deadlineMillis);
    }
}
