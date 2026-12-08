package io.github.returnaction.fitness.challenge.discovery.controller;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeDetailService;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Возвращает карточку публичного челленджа авторизованному игроку. */
@RestController
@RequiredArgsConstructor
public class ChallengeDetailController {
    private final ChallengeDetailService details;

    /** Читает полную карточку по UUID без изменения участия. */
    @GetMapping("/api/v1/challenges/{challengeId}")
    public ChallengeDetail get(@PathVariable UUID challengeId,
                               @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) String requestId,
                               @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadline) {
        return details.read(challengeId, requestId, deadline);
    }
}
