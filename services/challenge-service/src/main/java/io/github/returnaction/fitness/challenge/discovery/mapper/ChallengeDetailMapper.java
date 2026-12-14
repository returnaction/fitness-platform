package io.github.returnaction.fitness.challenge.discovery.mapper;

import io.github.returnaction.fitness.challenge.discovery.dto.ChallengeDetail;
import io.github.returnaction.fitness.challenge.discovery.dto.ParticipantProfile;
import io.github.returnaction.fitness.challenge.discovery.dto.PublishedChallengeSnapshot;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import org.springframework.stereotype.Component;

import java.util.List;

/** Собирает карточку из опубликованной программы и публичных профилей участников. */
@Component
public class ChallengeDetailMapper {

    public ChallengeDetail toDetail(PublishedChallengeSnapshot challenge, List<ParticipantProfile> profiles) {
        List<ChallengeDetail.Participant> participants = profiles.stream()
            .map(profile -> new ChallengeDetail.Participant(
                profile.publicProfileId(),
                profile.nickname(),
                profile.userId().equals(challenge.creator())))
            .toList();

        return new ChallengeDetail(
            challenge.id(),
            challenge.title(),
            challenge.description(),
            challenge.mode(),
            challenge.status(),
            challenge.stakeAmount(),
            challenge.minParticipants(),
            challenge.maxParticipants(),
            participants.size(),
            challenge.startMode(),
            challenge.scheduledAt(),
            challenge.status() == ChallengeStatus.CANCELLED,
            challenge.myRefundStatus(),
            challenge.days(),
            participants
        );
    }
}
