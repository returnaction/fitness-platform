package io.github.returnaction.fitness.challenge.start.service;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Запускает турнир при заполнении или принимает решение о старте и отмене по расписанию. */
@Service
@RequiredArgsConstructor
public class ChallengeStartService {

    private final ChallengeRepository challenges;
    private final ChallengeParticipantRepository participants;
    private final Clock clock;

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

    /** После окончания набора запускает турнир или отменяет его и назначает возвраты. */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public void startOrCancelChallenge(UUID challengeId) {
        Optional<ChallengeEntity> locked = challenges.lockById(challengeId);
        if (locked.isEmpty()) {
            return;
        }
        ChallengeEntity challenge = locked.get();
        if (challenge.getStatus() != ChallengeStatus.OPEN || challenge.getStartMode() != ChallengeStartMode.AT_SCHEDULE) {
            return;
        }
        Instant now = clock.instant();
        if (now.isBefore(challenge.getScheduledStartAt())) {
            return;
        }
        long joined = participants.countJoinedParticipants(challengeId);
        if (joined >= challenge.getMinParticipants()) {
            startChallenge(challenge, now);
            return;
        }
        challenge.cancelForInsufficientParticipants(now);
        participants.scheduleParticipantRefunds(challengeId, now);
    }

    /** После проверки условия старта фиксирует состав и расписание одним коммитом вызывающего кода. */
    private void startChallenge(ChallengeEntity challenge, Instant now) {
        challenge.start(now);
        participants.markJoinedParticipantsActive(challenge.getId(), now);
    }
}
