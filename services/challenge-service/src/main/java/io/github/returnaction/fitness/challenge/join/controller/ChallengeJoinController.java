package io.github.returnaction.fitness.challenge.join.controller;

import io.github.returnaction.fitness.challenge.join.dto.JoinedResponse;
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import io.github.returnaction.fitness.challenge.publication.dto.PendingChallengeResponse;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import java.util.Collections;
import java.util.UUID;

/** Принимает вступление только от игрока из проверенной сессии. */
@RestController
@RequiredArgsConstructor
public class ChallengeJoinController {
    private final ChallengeJoinService joins;

    /** Проверяет форму команды и возвращает участие или ссылку на результат. */
    @PostMapping("/api/v1/challenges/{challengeId}/joins")
    public ResponseEntity<?> join(@AuthenticationPrincipal UUID player, @PathVariable UUID challengeId,
                                  @RequestHeader("Idempotency-Key") UUID idempotencyKey,
                                  @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) String requestId,
                                  HttpServletRequest request) throws ServletRequestBindingException {
        var keys = Collections.list(request.getHeaders("Idempotency-Key"));
        if (request.getQueryString() != null || keys.size() != 1
                || !idempotencyKey.toString().equalsIgnoreCase(keys.getFirst())) {
            throw new ServletRequestBindingException("Invalid join request");
        }
        OperationResponse<JoinedResponse> result = joins.join(player, challengeId, idempotencyKey, requestId);
        return switch (result.status()) {
            case "SUCCEEDED" -> ResponseEntity.ok(result.result());
            case "FAILED" -> throw new JoinRejectedException(result.error().code());
            case "PENDING" -> ResponseEntity.accepted().body(PendingChallengeResponse.from(result.operationId()));
            default -> throw new IllegalStateException("Unknown join status");
        };
    }
}
