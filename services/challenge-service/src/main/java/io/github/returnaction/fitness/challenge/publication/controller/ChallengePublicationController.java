package io.github.returnaction.fitness.challenge.publication.controller;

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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Принимает от автора запрос на публикацию и возвращает HTTP-ответ с созданным челленджем или ссылкой на
 * статус заявки.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/challenges")
public class ChallengePublicationController {

    private final ChallengePublicationService publicationService;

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
}
