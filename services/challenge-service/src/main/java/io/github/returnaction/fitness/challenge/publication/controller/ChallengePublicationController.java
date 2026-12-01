package io.github.returnaction.fitness.challenge.publication.controller;

import io.github.returnaction.fitness.challenge.publication.service.ChallengePublicationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import io.github.returnaction.fitness.challenge.publication.dto.CreateChallengeRequest;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/challenges")
public class ChallengePublicationController {
    private final ChallengePublicationService publicationService;

    @PostMapping
    public ResponseEntity<?> publish(@AuthenticationPrincipal UUID author,
                                     @RequestHeader("Idempotency-Key") String key,
                                     @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
                                     @Valid @RequestBody CreateChallengeRequest body) {
        return publicationService.publish(author, PublicationId.parse(key), body, authorization.substring(7));
    }
}
