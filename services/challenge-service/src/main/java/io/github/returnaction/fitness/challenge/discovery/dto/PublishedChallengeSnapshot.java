package io.github.returnaction.fitness.challenge.discovery.dto;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.RefundStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Данные карточки из БД Challenge. Список memberIds содержит внутренние ID участников
 * в порядке вступления, по которым сервис запрашивает публичные профили в Accounts.
 */
public record PublishedChallengeSnapshot(UUID id,
                                         UUID creator,
                                         String title,
                                         String description,
                                         ChallengeMode mode,
                                         ChallengeStatus status,
                                         long stakeAmount,
                                         int minParticipants,
                                         Integer maxParticipants,
                                         ChallengeStartMode startMode,
                                         Instant scheduledAt,
                                         RefundStatus myRefundStatus,
                                         List<ChallengeDetail.Day> days,
                                         List<UUID> memberIds) {
    public PublishedChallengeSnapshot {
        days = List.copyOf(days);
        memberIds = List.copyOf(memberIds);
    }

    /**
     * Собирает ответ игроку из программы челленджа и публичных профилей участников.
     */
    public ChallengeDetail toChallengeDetail(List<ParticipantProfile> profiles) {

        List<ChallengeDetail.Participant> participants = profiles.stream()
            .map(profile -> new ChallengeDetail.Participant(
                profile.publicProfileId(),
                profile.nickname(),
                profile.userId().equals(creator)))
            .toList();

        return new ChallengeDetail(
            id,
            title,
            description,
            mode,
            status,
            stakeAmount,
            minParticipants,
            maxParticipants,
            participants.size(),
            startMode,
            scheduledAt,
            status == ChallengeStatus.CANCELLED,
            myRefundStatus,
            days,
            participants
        );
    }
}
