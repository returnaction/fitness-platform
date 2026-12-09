package io.github.returnaction.fitness.challenge.publication.controller;

import io.github.returnaction.fitness.challenge.join.dto.JoinedResponse;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.join.service.ChallengeJoinService;
import io.github.returnaction.fitness.challenge.join.service.JoinResult;
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Возвращает владельцу состояние его публикации или вступления.
 */
@RestController
@RequiredArgsConstructor
public class ChallengeOperationController {

    private static final int JOIN_OPERATION_UUID_VERSION = 8;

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

        if (operationId.version() == JOIN_OPERATION_UUID_VERSION) {
            return joinStatus(operationId, joins.status(owner, operationId), requestId);
        }
        return publication.status(owner, operationId, requestId);
    }

    /** Формирует ответ владельцу, привязывая причину отказа к текущему GET. */
    private OperationResponse<JoinedResponse> joinStatus(UUID operationId, JoinResult result, String requestId) {
        return switch (result) {
            case JoinResult.Joined joined -> new OperationResponse<>(operationId, "SUCCEEDED",
                JoinedResponse.from(joined.challengeId()), null);
            case JoinResult.Pending pending -> new OperationResponse<>(pending.operationId(), "PENDING", null, null);
            case JoinResult.Rejected rejected -> new OperationResponse<>(operationId, "FAILED", null,
                new ApiErrorResponse.Error(rejected.code(), JoinRejectedException.description(rejected.code()),
                    List.of(), requestId));
        };
    }
}
