package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePageResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinedChallenge;
import io.github.returnaction.fitness.challenge.discovery.dto.PublishedChallengeSnapshot;
import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeDetailStatusException;
import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeNotFoundException;
import io.github.returnaction.fitness.challenge.program.entity.CancellationReason;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Читает список доступных челленджей и данные для карточки из базы Challenge.
 */
@Service
@RequiredArgsConstructor
public class ChallengeQueryService {

    private final ChallengeRepository challengeRepo;
    private final ChallengeParticipantRepository challengeParticipantRepo;
    private final PublishedTaskReader taskReader;

    /**
     * Читает одну дополнительную карточку для определения следующей страницы.
     */
    @Transactional(readOnly = true)
    public ChallengePageResponse<JoinableChallenge> getJoinableChallenges(UUID player, int limit, UUID cursor) {
        List<JoinableChallenge> rows = challengeRepo.findJoinable(player, cursor, Limit.of(limit + 1));
        return page(rows, limit, JoinableChallenge::challengeId);
    }

    /**
     * Проверяет доступ и полностью загружает программу и список участников.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublishedChallengeSnapshot loadPublishedChallengeSnapshot(UUID challengeId, UUID player) {

        // Находим челлендж по ID.
        ChallengeEntity challenge = challengeRepo.findById(challengeId)
            .orElseThrow(ChallengeNotFoundException::new);

        // При отмене за недобор карточку видят участники, каждый со статусом своей ставки.
        RefundStatus myRefundStatus = null;
        if (challenge.getCancellationReason() == CancellationReason.INSUFFICIENT_PARTICIPANTS) {
            myRefundStatus = challengeParticipantRepo.findRefundStatusForPlayer(challengeId, player)
                .orElseThrow(ChallengeDetailStatusException::new);
        } else if (challenge.getStatus() != ChallengeStatus.OPEN && challenge.getStatus() != ChallengeStatus.ACTIVE) {
            throw new ChallengeDetailStatusException();
        }

        // Загружаем программу по дням вместе с заданиями каждого дня.
        List<ChallengeDetail.Day> days = challengeRepo.findProgram(challengeId).stream()
            .map(day -> new ChallengeDetail.Day(
                day.getDayNumber(),
                day.getOpensAt(),
                day.getDeadlineAt(),
                day.getTasks().stream()
                    .map(taskReader::read).toList()))
            .toList();

        // Получаем ID участников в порядке вступления.
        List<UUID> challengeParticipants = challengeParticipantRepo.findMemberIds(challengeId);

        // Собираем снимок карточки. Профили участников сервис добавит после чтения БД.
        return new PublishedChallengeSnapshot(
            challengeId,
            challenge.getCreatorUserId(),
            challenge.getTitle(),
            challenge.getDescription(),
            challenge.getMode(),
            challenge.getStatus(),
            challenge.getStakeAmount(),
            challenge.getMinParticipants(),
            challenge.getMaxParticipants(),
            challenge.getStartMode(),
            challenge.getScheduledStartAt(),
            myRefundStatus,
            days,
            challengeParticipants
        );
    }

    @Transactional(readOnly = true)
    public ChallengePageResponse<JoinedChallenge> getMyChallenges(UUID user, int limit, UUID cursor) {
        List<JoinedChallenge> rows = challengeRepo.findJoined(user, cursor, Limit.of(limit + 1));
        return page(rows, limit, JoinedChallenge::challengeId);
    }

    private <T> ChallengePageResponse<T> page(List<T> rows, int limit, Function<T, UUID> challengeId) {
        if (rows.size() <= limit) {
            return new ChallengePageResponse<>(rows, null);
        }
        List<T> items = rows.subList(0, limit);
        return new ChallengePageResponse<>(items, challengeId.apply(items.getLast()));
    }
}
