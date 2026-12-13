package io.github.returnaction.fitness.challenge.discovery.controller;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePageResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.MyChallengePageResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.MyTasksResponse;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeDetailService;
import io.github.returnaction.fitness.challenge.discovery.service.ChallengeQueryService;
import io.github.returnaction.fitness.challenge.discovery.service.MyTasksService;
import io.github.returnaction.fitness.challenge.shared.web.RequestIdFilter;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Возвращает игроку список доступных челленджей и карточку публичного челленджа.
 */
@RestController
@RequestMapping("/api/v1/challenges")
@RequiredArgsConstructor
public class ChallengeDiscoveryController {

    private final ChallengeQueryService queryService;
    private final ChallengeDetailService details;
    private final MyTasksService myTasksService;


    /**
     * Возвращает карточки после переданного курсора в порядке возрастания UUID.
     */
    @GetMapping
    public ChallengePageResponse list(@AuthenticationPrincipal UUID player,
                                      @RequestParam(defaultValue = "20") @Min(20) @Max(100) int limit,
                                      @RequestParam(required = false) UUID cursor) {
        return queryService.getJoinableChallenges(player, limit, cursor);
    }

    /**
     * Читает полную карточку по UUID без изменения участия.
     */
    @GetMapping("/{challengeId}")
    public ChallengeDetail get(@PathVariable UUID challengeId,
                               @AuthenticationPrincipal UUID player,
                               @RequestAttribute(RequestIdFilter.REQUEST_ID_ATTRIBUTE) String requestId,
                               @RequestHeader(value = "X-Request-Deadline-Millis", required = false) Long deadline) {
        return details.getChallengeDetail(challengeId, player, requestId, deadline);
    }

    /**
     * Возвращает текущие челленджи игрока, включая те, которые он создал сам.
     * Если игрок выбыл, он всё ещё видит челлендж, пока тот идёт.
     *
     * @param user   ID игрока, который открыл список
     * @param limit  сколько челленджей показать на странице (от 20 до 100, по умолчанию 20)
     * @param cursor для первой страницы — null, для следующей — nextCursor из предыдущего ответа
     * @return страница челленджей игрока. На последней странице nextCursor равен null
     */
    @GetMapping("/me")
    public MyChallengePageResponse getMyChallenges(@AuthenticationPrincipal UUID user,
                                                   @RequestParam(defaultValue = "20") @Min(20) @Max(100) int limit,
                                                   @RequestParam(required = false) UUID cursor) {

        return queryService.getMyChallenges(user, limit, cursor);
    }

    /**
     * Возвращает текущие задания игрока во всех его активных турнирах.
     */
    @GetMapping("/me/tasks")
    public MyTasksResponse getMyTasks(@AuthenticationPrincipal UUID playerId) {
        return myTasksService.getMyTasks(playerId);
    }
}
