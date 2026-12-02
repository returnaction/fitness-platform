package io.github.returnaction.fitness.challenge.publication.controller;

import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Позволяет автору узнать, чем закончилась публикация, для которой он получил ID операции.
 */
@RestController
@RequiredArgsConstructor
public class ChallengeOperationController {

    private final ChallengePublicationService publication;
    private final ChallengeJoinService joins;

    /**
     * Передаёт сервису ID операции из адреса и ID текущего автора. Возвращает состояние заявки и, когда
     * работа завершена, результат или причину отказа.
     */
    @GetMapping("/api/v1/challenge-operations/{operationId}")
    public OperationResponse<?> status(@AuthenticationPrincipal UUID owner,
                                       @PathVariable UUID operationId,
                                       @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) String requestId) {

        if (operationId.version() == 8) {
            return joins.status(owner, operationId, requestId);
        }
        return publication.status(owner, operationId, requestId);
    }
}
