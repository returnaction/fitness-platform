package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.dto.ChallengePageResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinableChallenge;
import io.github.returnaction.fitness.challenge.discovery.dto.JoinedChallenge;
import io.github.returnaction.fitness.challenge.discovery.dto.MyChallengePageResponse;
import io.github.returnaction.fitness.challenge.discovery.dto.PublishedChallengeSnapshot;
import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeDetailStatusException;
import io.github.returnaction.fitness.challenge.discovery.exception.ChallengeNotFoundException;
import io.github.returnaction.fitness.challenge.program.entity.CancellationReason;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.program.snapshot.TaskSnapshot;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

/**
 * Читает список доступных челленджей и данные для карточки из базы Challenge.
 */
@Service
@RequiredArgsConstructor
public class ChallengeQueryService {

    private final ChallengeRepository challengeRepo;
    private final ChallengeParticipantRepository challengeParticipantRepo;
    private final ObjectMapper mapper;

    /**
     * Читает одну дополнительную карточку для определения следующей страницы.
     */
    @Transactional(readOnly = true)
    public ChallengePageResponse getJoinableChallenges(UUID player, int limit, UUID cursor) {
        List<JoinableChallenge> challengesList = challengeRepo.findJoinable(player, cursor, Limit.of(limit + 1));
        if (challengesList.size() <= limit) {
            return new ChallengePageResponse(challengesList, null);
        }
        List<JoinableChallenge> items = challengesList.subList(0, limit);
        return new ChallengePageResponse(items, items.getLast().challengeId());
    }

    /**
     * Проверяет доступ и полностью загружает программу и список участников.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PublishedChallengeSnapshot loadPublishedChallengeSnapshot(UUID challengeId, UUID player) {

        // Шаг 1: находим челлендж по ID.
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

        // Шаг 3: загружаем программу по дням вместе с заданиями каждого дня.
        List<ChallengeDetail.Day> days = challengeRepo.findProgram(challengeId).stream()
            .map(day -> new ChallengeDetail.Day(
                day.getDayNumber(),
                day.getOpensAt(),
                day.getDeadlineAt(),
                day.getTasks().stream()
                    .map(this::task).toList()))
            .toList();

        // Шаг 4: получаем ID участников в порядке вступления.
        List<UUID> challengeParticipants = challengeParticipantRepo.findMemberIds(challengeId);

        // Шаг 5: собираем снимок карточки. Профили участников сервис добавит после чтения БД.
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

    /**
     * Извлекает текст и цель из снимков публикации.
     */
    private ChallengeDetail.Task task(ChallengeTaskEntity task) {

        TaskSnapshot exercise = mapper.readValue(task.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = mapper.readValue(task.getTargetSnapshot(), TaskSnapshot.Target.class);

        return new ChallengeDetail.Task(
            task.getId(),
            task.getPosition(),
            exercise.exerciseId(),
            exercise.variationId(),
            exercise.exerciseName(),
            exercise.variationName(),
            exercise.description(),
            exercise.instructions(),
            target
        );
    }

    @Transactional(readOnly = true)
    public MyChallengePageResponse getMyChallenges(UUID user, @Min(20) @Max(100) int limit, UUID cursor) {

        List<JoinedChallenge> joinedList = challengeRepo.findJoined(user, cursor, Limit.of(limit + 1));

        if (joinedList.size() <= limit) {
            return new MyChallengePageResponse(joinedList, null);
        }

        List<JoinedChallenge> items = joinedList.subList(0, limit);
        return new MyChallengePageResponse(items, items.getLast().challengeId());
    }
}
