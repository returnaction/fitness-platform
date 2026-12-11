package io.github.returnaction.fitness.challenge.start.service;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Запускает турнир в транзакции, которая уже заблокировала его строку. */
@Service
@RequiredArgsConstructor
public class ChallengeStartService {

    private final ChallengeParticipantRepository participants;

    /** Учитывает все подтверждённые места, включая место, сохранённое в текущей транзакции. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void startWhenFull(ChallengeEntity challenge, Instant now) {

        if (challenge.getStatus() != ChallengeStatus.OPEN || challenge.getStartMode() != ChallengeStartMode.WHEN_FULL) {
            return;
        }
        long joinedParticipantCount = participants.countJoinedParticipants(challenge.getId());
        if (joinedParticipantCount == challenge.getMaxParticipants()) {
            startChallenge(challenge, now);
        }
    }

    /** После проверки условия старта фиксирует состав и расписание одним коммитом вызывающего кода. */
    @Transactional(propagation = Propagation.MANDATORY)
    void startChallenge(ChallengeEntity challenge, Instant now) {
        challenge.start(now);
        participants.markJoinedParticipantsActive(challenge.getId(), now);
    }
}
