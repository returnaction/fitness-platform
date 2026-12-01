package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePage;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePageRequest;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/** Формирует страницу доступных игроку челленджей с курсором продолжения. */
@Service
@RequiredArgsConstructor
public class ChallengeDiscoveryService {

    private final ChallengeRepository challenges;

    /** Читает одну дополнительную карточку для определения следующей страницы. */
    public ChallengePage list(UUID player, ChallengePageRequest page) {
        List<JoinableChallenge> rows = challenges.findJoinable(player, page.cursor(), Limit.of(page.limit() + 1));
        if (rows.size() <= page.limit()) {
            return new ChallengePage(rows, null);
        }
        List<JoinableChallenge> items = rows.subList(0, page.limit());
        return new ChallengePage(items, items.getLast().challengeId());
    }
}
