package io.github.returnaction.fitness.challenge.discovery.controller;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePage;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePageRequest;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeDiscoveryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Возвращает список открытых челленджей для игрока из проверенной сессии. */
@RestController
@RequiredArgsConstructor
public class ChallengeDiscoveryController {

    private final ChallengeDiscoveryService discovery;

    /** Возвращает карточки после переданного курсора в порядке возрастания UUID. */
    @GetMapping("/api/v1/challenges")
    public ChallengePage list(@AuthenticationPrincipal UUID player,
                              @RequestParam MultiValueMap<String, String> parameters)
            throws ServletRequestBindingException {
        return discovery.list(player, ChallengePageRequest.parse(parameters));
    }
}
