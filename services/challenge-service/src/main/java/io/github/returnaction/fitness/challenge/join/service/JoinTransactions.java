package io.github.returnaction.fitness.challenge.join.service;

import io.github.returnaction.fitness.challenge.join.dto.JoinAttemptResult;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity.Phase;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStartMode;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeStatus;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeVisibility;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.program.repository.ChallengeRepository;
import io.github.returnaction.fitness.challenge.start.service.ChallengeStartService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity.Phase.*;

/** Выполняет локальные переходы попытки между обращениями к Coins. */
@Service
@RequiredArgsConstructor
public class JoinTransactions {
    private final JoinOperationRepository joinOperationRepo;
    private final ChallengeRepository challengeRepo;
    private final ChallengeParticipantRepository challengeParticipantRepo;
    private final ChallengeStartService challengeStartService;
    private final Clock clock;

    /** Ищет ключ прежде условий набора, включая повтор во время ожидания блокировки. */
    @Transactional
    public JoinAttemptResult register(UUID player, UUID challengeId, UUID key) {
        Optional<ChallengeJoinOperationEntity> existing = joinOperationRepo.findByUserIdAndIdempotencyKey(player, key);
        if (existing.isPresent()) {
            return replay(existing.get(), challengeId);
        }

        Optional<ChallengeEntity> lockedGroup = challengeRepo.lockById(challengeId);
        // Пока ждали блокировку, другой запрос мог зарегистрировать этот ключ.
        existing = joinOperationRepo.findByUserIdAndIdempotencyKey(player, key);
        if (existing.isPresent()) {
            return replay(existing.get(), challengeId);
        }

        ChallengeEntity group = lockedGroup.filter(candidate -> candidate.getVisibility() == ChallengeVisibility.PUBLIC)
            .orElseThrow(() -> new JoinRejectedException("challenge_not_found"));
        if (joinOperationRepo.hasPending(player, challengeId)) {
            throw new JoinRejectedException("join_in_progress");
        }
        String reason = rejection(group, player, clock.instant(), "recruitment_closed");
        if (reason != null) {
            throw new JoinRejectedException(reason);
        }

        return insertOrReplayAttempt(player, group, key);
    }

    /** Сохраняет новую попытку. Если другой запрос занял ключ, проверяет челлендж сохранённой попытки. */
    private JoinAttemptResult insertOrReplayAttempt(UUID player, ChallengeEntity group, UUID key) {
        UUID challengeId = group.getId();
        int inserted = joinOperationRepo.insert(player, challengeId, key, group.getStakeAmount());
        ChallengeJoinOperationEntity saved = joinOperationRepo.findByUserIdAndIdempotencyKey(player, key).orElseThrow();
        return inserted == 1 ? new JoinAttemptResult(saved, true) : replay(saved, challengeId);
    }

    /** Для прежнего ключа проверяет совпадение челленджа. */
    static JoinAttemptResult replay(ChallengeJoinOperationEntity existing, UUID requested) {
        if (!requested.equals(existing.getChallengeId())) {
            throw new IdempotencyKeyConflictException();
        }
        return new JoinAttemptResult(existing, false);
    }

    /** Проверяет срок перед первым резервом. Для потерянного ответа повторяет исходную команду. */
    @Transactional
    public Optional<ChallengeJoinOperationEntity> claimRpc(UUID id, Phase expectedPhase) {
        ChallengeJoinOperationEntity attempt = joinOperationRepo.lockOperation(id);
        Instant now = clock.instant();

        if (!attempt.isDue(expectedPhase, now)) {
            return Optional.empty();
        }
        if (attempt.reserveNeverStarted() && hasScheduledStartPassed(attempt.getChallengeId(), now)) {
            attempt.fail("scheduled_start_passed");
            return Optional.empty();
        }

        attempt.scheduleRetry(now.plusSeconds(5));
        return Optional.of(attempt);
    }

    /** Читает условия челленджа и проверяет срок перед первым резервом. */
    private boolean hasScheduledStartPassed(UUID challengeId, Instant now) {
        ChallengeEntity group = challengeRepo.findById(challengeId).orElseThrow();
        return expired(group, now);
    }

    /** Записывает ответ только пока попытка ждёт резерва. */
    @Transactional
    public void reserved(UUID id, UUID hold) {
        ChallengeJoinOperationEntity operation = joinOperationRepo.lockOperation(id);
        if (operation.getStatus() == PENDING_RESERVE) {
            operation.reserved(hold, clock.instant());
        }
    }

    /** Сохраняет окончательный отказ Coins для последующих повторов ключа. */
    @Transactional
    public void insufficientFunds(UUID id) {
        ChallengeJoinOperationEntity operation = joinOperationRepo.lockOperation(id);
        if (operation.getStatus() == PENDING_RESERVE) {
            operation.fail("insufficient_coins");
        }
    }

    /** Coins подтвердил резерв другой команды. Сохраняет отказ с учётом уже записанного участия. */
    @Transactional
    public void rejectConflictingReservation(UUID id) {
        ChallengeJoinOperationEntity operation = joinOperationRepo.lockOperation(id);
        if (operation.getStatus() == PENDING_RESERVE) {
            boolean joined = challengeParticipantRepo.existsByChallengeIdAndUserId(operation.getChallengeId(), operation.getUserId());
            operation.fail(joined ? "already_joined" : "stake_already_reserved");
        }
    }

    /** Останавливает автоматические повторы при постоянной ошибке RPC. */
    @Transactional
    public void awaitReview(UUID id, Phase expected) {
        ChallengeJoinOperationEntity operation = joinOperationRepo.lockOperation(id);
        if (operation.getStatus() == expected) {
            operation.scheduleRetry(null);
        }
    }

    /** Под блокировками попытки и группы фиксирует либо участие, либо команду возврата. */
    @Transactional
    public void confirmParticipationOrPrepareRelease(UUID attemptId) {
        ChallengeJoinOperationEntity operation = joinOperationRepo.lockOperation(attemptId);
        if (operation.getStatus() != RESERVED) {
            return;
        }
        ChallengeEntity group = challengeRepo.lockById(operation.getChallengeId()).orElseThrow();
        Instant checkedAt = clock.instant();
        // Если последнее место уже запустило турнир, эта попытка должна вернуть свой резерв.
        String closedReason = group.getStatus() == ChallengeStatus.ACTIVE && group.getStartMode() == ChallengeStartMode.WHEN_FULL
            ? "challenge_full" : "recruitment_closed";
        String reason = rejection(group, operation.getUserId(), checkedAt, closedReason);
        if (reason != null) {
            operation.release(reason, checkedAt);
        } else {
            challengeParticipantRepo.save(group.join(operation.getUserId(), checkedAt));
            operation.confirm();
            if (group.getStartMode() == ChallengeStartMode.WHEN_FULL) {
                challengeStartService.startWhenFull(group, checkedAt);
            }
        }
    }

    /** Проверяет доступность набора для конкретного игрока в момент проверки. */
    private String rejection(ChallengeEntity group, UUID player, Instant now, String closedReason) {
        if (group.getVisibility() != ChallengeVisibility.PUBLIC) {
            return "challenge_not_found";
        }
        if (challengeParticipantRepo.existsByChallengeIdAndUserId(group.getId(), player)) {
            return "already_joined";
        }
        if (group.getStatus() != ChallengeStatus.OPEN) {
            return closedReason;
        }
        if (expired(group, now)) {
            return "scheduled_start_passed";
        }
        if (group.getMaxParticipants() != null
                && challengeParticipantRepo.countByChallengeId(group.getId()) >= group.getMaxParticipants()) {
            return "challenge_full";
        }
        return null;
    }

    /** Сравнивает момент проверки с назначенным стартом. */
    private boolean expired(ChallengeEntity group, Instant now) {
        return group.getStartMode() == ChallengeStartMode.AT_SCHEDULE && !now.isBefore(group.getScheduledStartAt());
    }

    /** После подтверждения Coins завершает ранее начатый возврат. */
    @Transactional
    public void released(UUID id) {
        ChallengeJoinOperationEntity operation = joinOperationRepo.lockOperation(id);
        if (operation.getStatus() == RELEASING) {
            operation.fail(operation.getFailureCode());
        }
    }
}
