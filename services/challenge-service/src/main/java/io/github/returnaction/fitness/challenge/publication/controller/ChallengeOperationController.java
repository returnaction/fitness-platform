package io.github.returnaction.fitness.challenge.publication.controller;

import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class ChallengeOperationController {
    private final ChallengePublicationService publication;

    @GetMapping("/api/v1/challenge-operations/{operationId}")
    public OperationResponse status(@AuthenticationPrincipal UUID owner, @PathVariable String operationId,
                                    @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) String requestId) {
        return publication.status(owner, PublicationId.parse(operationId), requestId);
    }
}
