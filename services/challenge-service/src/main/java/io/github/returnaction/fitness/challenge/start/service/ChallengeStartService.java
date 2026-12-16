package io.github.returnaction.fitness.challenge.start.service;

import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.progress.repository.TaskProgressRepository;
import java.time.Clock;
import java.time.Instant;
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

    private final ChallengeRepository challengeRepo;
    private final ChallengeParticipantRepository participants;
    private final TaskProgressRepository taskProgressRepo;
    private final Clock clock;

    /** Запускает открытый турнир WHEN_FULL, если все места подтверждены. Вызывается под блокировкой турнира. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void startWhenFull(ChallengeEntity challenge, Instant now) {

        long joinedParticipantCount = participants.countJoinedParticipants(challenge.getId());
        if (joinedParticipantCount == challenge.getMaxParticipants()) {
            startChallenge(challenge, now);
        }
    }

    /** Обрабатывает выбранный планировщиком турнир AT_SCHEDULE. Если идёт вступление, ждёт блокировку до секунды. */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW, timeout = 3)
    public void startOrCancelChallenge(UUID challengeId) {
        ChallengeEntity challenge = challengeRepo.lockForScheduledStart(challengeId).orElseThrow();
        if (challenge.getStatus() != ChallengeStatus.OPEN) {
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
        taskProgressRepo.initialize(challenge.getId());
    }
}
