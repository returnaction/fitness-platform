package io.github.returnaction.fitness.challenge.publication.controller;

import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeResponse;
import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import io.github.returnaction.fitness.challenge.publication.validation.ChallengeProgramValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/challenges")
public class ChallengePublicationController {

    private final ChallengeProgramValidator programValidator;
    private final ChallengePublicationService publicationService;

    @InitBinder("createChallengeRequest")
    void initCreateChallengeBinder(WebDataBinder binder) {
        binder.addValidators(programValidator);
    }

//    @PostMapping
//    public ResponseEntity<?> createChallenge(@AuthenticationPrincipal UUID creatorUserId,
//                                                                   @RequestHeader("Idempotency-Key") UUID idempotencyKey,
//                                                                   @Valid @RequestBody CreateChallengeRequest request) {
//        return publicationService.findPreviousOperation(creatorUserId, idempotencyKey, request);
//    }

}
