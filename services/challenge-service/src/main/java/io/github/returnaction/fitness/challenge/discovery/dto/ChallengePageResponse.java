package io.github.returnaction.fitness.challenge.discovery.dto;

import java.util.List;
import java.util.UUID;

/** Страница доступных челленджей. При наличии продолжения курсор указывает на последнюю карточку. */
public record ChallengePageResponse(List<JoinableChallenge> items, UUID nextCursor) {

    /** Фиксирует состав и порядок карточек на момент создания страницы. */
    public ChallengePageResponse {
        items = List.copyOf(items);
    }
}
