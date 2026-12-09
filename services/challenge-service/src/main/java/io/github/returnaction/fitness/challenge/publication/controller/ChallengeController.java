package io.github.returnaction.fitness.challenge.publication.controller;

import io.github.returnaction.fitness.challenge.join.dto.JoinedResponse;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import io.github.returnaction.fitness.challenge.join.service.JoinResult;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PendingChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.dto.PublicationResult;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Принимает запросы на публикацию челленджа и вступление игрока.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/challenges")
public class ChallengeController {

    private final ChallengePublicationService publicationService;
    private final ChallengeJoinService challengeJoinService;

    /**
     * Принимает POST с программой челленджа.
     *
     * <ol>
     *   <li>Получает автора из контекста безопасности, ключ из заголовка и проверенное Spring тело
     *       запроса.</li>
     *   <li>Передаёт их сервису вместе с токеном автора для обращения к Catalog.</li>
     *   <li>Возвращает HTTP 201 для созданного челленджа или HTTP 202, пока заявка в работе.</li>
     * </ol>
     */
    @PostMapping
    public ResponseEntity<PublicationResult> publish(@AuthenticationPrincipal UUID author,
                                                     @RequestHeader("Idempotency-Key") UUID idempotencyKey,
                                                     @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                                     @Valid @RequestBody CreateChallengeRequest body) {

        PublicationResult result = publicationService.publish(author, idempotencyKey, body, authorization.substring(7));
        return switch (result) {
            case CreateChallengeResponse created -> ResponseEntity.status(HttpStatus.CREATED).body(created);
            case PendingChallengeResponse pending -> ResponseEntity.accepted().body(pending);
        };
    }

    /**
     * Принимает заявку на вступление и возвращает результат её обработки.
     */
    @PostMapping("/{challengeId}/joins")
    public ResponseEntity<?> join(@AuthenticationPrincipal UUID player,
                                  @PathVariable UUID challengeId,
                                  @RequestHeader("Idempotency-Key") UUID idempotencyKey) {

        JoinResult result = challengeJoinService.join(player, challengeId, idempotencyKey);

        return switch (result) {
            case JoinResult.Joined joined -> ResponseEntity.ok(JoinedResponse.from(joined.challengeId()));
            case JoinResult.Rejected rejected -> throw new JoinRejectedException(rejected.code());
            case JoinResult.Pending pending -> ResponseEntity.accepted().body(PendingChallengeResponse.from(pending.operationId()));
        };
    }
}
