package io.github.returnaction.fitness.challenge.join.service;

import io.github.returnaction.fitness.challenge.join.entity.ChallengeJoinOperationEntity;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.join.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.publication.entity.*;
import io.github.returnaction.fitness.challenge.publication.exception.IdempotencyKeyConflictException;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeParticipantRepository;
import io.github.returnaction.fitness.challenge.publication.repository.ChallengeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static io.github.returnaction.fitness.challenge.join.entity.ChallengeJoinOperationEntity.Phase.*;

/** Выполняет локальные переходы попытки между обращениями к Coins. */
@Service
@Transactional
@RequiredArgsConstructor
public class JoinTransactions {
    private final JoinOperationRepository operations;
    private final ChallengeRepository challenges;
    private final ChallengeParticipantRepository participants;

    /** Сохранённая операция и признак первой обработки запроса. */
    public record Registration(ChallengeJoinOperationEntity operation, boolean created) {}

    /** Ищет ключ прежде условий набора, включая повтор во время ожидания блокировки. */
    public Registration register(UUID player, UUID challengeId, UUID key) {
        Optional<ChallengeJoinOperationEntity> existing = operations.findByUserIdAndIdempotencyKey(player, key);
        if (existing.isPresent()) {
            return replay(existing.get(), challengeId);
        }
        Optional<ChallengeEntity> challenge = challenges.lockForJoin(challengeId);
        existing = operations.findByUserIdAndIdempotencyKey(player, key);
        if (existing.isPresent()) {
            return replay(existing.get(), challengeId);
        }
        ChallengeEntity group = challenge.filter(candidate -> candidate.getVisibility() == ChallengeVisibility.PUBLIC)
            .orElseThrow(() -> new JoinRejectedException("challenge_not_found"));
        if (operations.hasPending(player, challengeId)) {
            throw new JoinRejectedException("join_in_progress");
        }
        String reason = rejection(group, player, operations.databaseTime());
        if (reason != null) {
            throw new JoinRejectedException(reason);
        }
        int inserted = operations.insert(player, challengeId, key, group.getStakeAmount());
        ChallengeJoinOperationEntity operation = operations.findByUserIdAndIdempotencyKey(player, key).orElseThrow();
        return inserted == 1 ? new Registration(operation, true) : replay(operation, challengeId);
    }

    /** Для прежнего ключа проверяет совпадение челленджа. */
    static Registration replay(ChallengeJoinOperationEntity existing, UUID requested) {
        if (!requested.equals(existing.getChallengeId())) {
            throw new IdempotencyKeyConflictException();
        }
        return new Registration(existing, false);
    }

    /** Проверяет срок перед первым резервом. Для потерянного ответа повторяет исходную команду. */
    public Optional<ChallengeJoinOperationEntity> claimRpc(UUID id, ChallengeJoinOperationEntity.Phase expected) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        Instant now = operations.databaseTime();
        if (operation.getStatus() != expected || operation.getNextAttemptAt() == null
                || operation.getNextAttemptAt().isAfter(now)) {
            return Optional.empty();
        }
        if (operation.reserveNeverStarted()) {
            ChallengeEntity group = challenges.findById(operation.getChallengeId()).orElseThrow();
            if (expired(group, now)) {
                operation.fail("scheduled_start_passed");
                return Optional.empty();
            }
        }
        operation.scheduleRetry(now.plusSeconds(5));
        return Optional.of(operation);
    }

    /** Записывает ответ только пока попытка ждёт резерва. */
    public void reserved(UUID id, UUID hold) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        if (operation.getStatus() == PENDING_RESERVE) {
            operation.reserved(hold, operations.databaseTime());
        }
    }

    /** Сохраняет окончательный отказ Coins для последующих повторов ключа. */
    public void insufficientFunds(UUID id) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        if (operation.getStatus() == PENDING_RESERVE) {
            operation.fail("insufficient_coins");
        }
    }

    /** Coins подтвердил резерв другой команды. Сохраняет отказ с учётом уже записанного участия. */
    public void rejectConflictingReservation(UUID id) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        if (operation.getStatus() == PENDING_RESERVE) {
            boolean joined = participants.existsByChallengeIdAndUserId(operation.getChallengeId(), operation.getUserId());
            operation.fail(joined ? "already_joined" : "stake_already_reserved");
        }
    }

    /** Останавливает автоматические повторы при постоянной ошибке RPC. */
    public void awaitReview(UUID id, ChallengeJoinOperationEntity.Phase expected) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        if (operation.getStatus() == expected) {
            operation.scheduleRetry(null);
        }
    }

    /** Под блокировками попытки и группы фиксирует либо участие, либо команду возврата. */
    public void decide(UUID id) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        if (operation.getStatus() != RESERVED) {
            return;
        }
        ChallengeEntity group = challenges.lockForJoin(operation.getChallengeId()).orElseThrow();
        Instant checkedAt = operations.databaseTime();
        String reason = rejection(group, operation.getUserId(), checkedAt);
        if (reason != null) {
            operation.release(reason, checkedAt);
        } else {
            participants.save(group.join(operation.getUserId(), checkedAt));
            operation.confirm();
        }
    }

    /** Проверяет доступность набора для конкретного игрока в момент проверки. */
    private String rejection(ChallengeEntity group, UUID player, Instant now) {
        if (group.getVisibility() != ChallengeVisibility.PUBLIC) {
            return "challenge_not_found";
        }
        if (participants.existsByChallengeIdAndUserId(group.getId(), player)) {
            return "already_joined";
        }
        if (group.getStatus() != ChallengeStatus.OPEN) {
            return "recruitment_closed";
        }
        if (expired(group, now)) {
            return "scheduled_start_passed";
        }
        if (group.getMaxParticipants() != null
                && participants.countByChallengeId(group.getId()) >= group.getMaxParticipants()) {
            return "challenge_full";
        }
        return null;
    }

    /** Сравнивает момент проверки с назначенным стартом. */
    private boolean expired(ChallengeEntity group, Instant now) {
        return group.getStartMode() == ChallengeStartMode.AT_SCHEDULE && !now.isBefore(group.getScheduledStartAt());
    }

    /** После подтверждения Coins завершает ранее начатый возврат. */
    public void released(UUID id) {
        ChallengeJoinOperationEntity operation = operations.lockOperation(id);
        if (operation.getStatus() == RELEASING) {
            operation.fail(operation.getFailureCode());
        }
    }
}
