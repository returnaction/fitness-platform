package io.github.returnaction.fitness.challenge.discovery.service;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeTaskEntity;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.publication.snapshot.TaskSnapshot;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.publication.entity.ChallengeStartMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Читает программу и состав из одного снимка PostgreSQL до обращения в Accounts. */
@Service
@RequiredArgsConstructor
public class ChallengeDetailSnapshot {
    private final ChallengeRepository challenges;
    private final ChallengeParticipantRepository participants;
    private final ObjectMapper mapper;

    /** Данные для дополнения карточки профилями после завершения транзакции. */
    public record Snapshot(UUID id, UUID creator, String title, String description, ChallengeMode mode,
                           ChallengeStatus status, long stakeAmount, int minParticipants, Integer maxParticipants,
                           ChallengeStartMode startMode, Instant scheduledAt, List<ChallengeDetail.Day> days,
                           List<UUID> memberIds) {
        public Snapshot {
            days = List.copyOf(days);
            memberIds = List.copyOf(memberIds);
        }

        /** Формирует внешний ответ, заменяя внутренние ID публичными профилями. */
        public ChallengeDetail withProfiles(List<ChallengeDetail.Participant> roster) {
            return new ChallengeDetail(id, title, description, mode, status, stakeAmount, minParticipants,
                maxParticipants, roster.size(), startMode, scheduledAt, days, roster);
        }
    }

    /** Проверяет доступ и полностью загружает программу и список участников. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot read(UUID id) {
        ChallengeEntity challenge = challenges.findById(id)
            .filter(row -> row.getVisibility() == ChallengeVisibility.PUBLIC)
            .orElseThrow(() -> new JoinRejectedException("challenge_not_found"));
        if (challenge.getStatus() != ChallengeStatus.OPEN && challenge.getStatus() != ChallengeStatus.ACTIVE) {
            throw new JoinRejectedException("recruitment_closed");
        }
        List<ChallengeDetail.Day> days = challenges.findProgram(id).stream()
            .map(day -> new ChallengeDetail.Day(day.getDayNumber(), day.getOpensAt(), day.getDeadlineAt(),
                day.getTasks().stream().map(this::task).toList()))
            .toList();
        List<UUID> members = participants.findMemberIds(id);
        if (!members.contains(challenge.getCreatorUserId())) {
            throw new IllegalStateException("Creator missing from published roster");
        }
        return new Snapshot(id, challenge.getCreatorUserId(), challenge.getTitle(), challenge.getDescription(),
            challenge.getMode(), challenge.getStatus(), challenge.getStakeAmount(), challenge.getMinParticipants(),
            challenge.getMaxParticipants(), challenge.getStartMode(), challenge.getScheduledStartAt(), days, members);
    }

    /** Извлекает текст и цель из снимков публикации. */
    private ChallengeDetail.Task task(ChallengeTaskEntity task) {
        TaskSnapshot exercise = mapper.readValue(task.getExerciseSnapshot(), TaskSnapshot.class);
        TaskSnapshot.Target target = mapper.readValue(task.getTargetSnapshot(), TaskSnapshot.Target.class);
        return new ChallengeDetail.Task(task.getId(), task.getPosition(), exercise.exerciseId(), exercise.variationId(),
            exercise.exerciseName(), exercise.variationName(), exercise.description(), exercise.instructions(), target);
    }
}
