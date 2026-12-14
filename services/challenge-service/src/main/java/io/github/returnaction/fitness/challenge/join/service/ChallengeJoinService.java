package io.github.returnaction.fitness.challenge.join.service;

import io.github.returnaction.fitness.challenge.join.dto.JoinAttemptResult;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity;
import io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity.Phase;
import io.github.returnaction.fitness.challenge.program.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import java.util.Optional;
import java.util.UUID;

import static io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity.Phase.PENDING_RESERVE;
import static io.github.returnaction.fitness.challenge.program.entity.ChallengeJoinOperationEntity.Phase.RELEASING;

/** Доводит сохранённую попытку до решения, вызывая Coins вне транзакций Challenge. */
@Service
@Slf4j
@RequiredArgsConstructor
public class ChallengeJoinService {

    private final JoinTransactions transactions;
    private final JoinOperationRepository operations;
    private final CoinReservationClient coins;

    /** Регистрирует запрос и возвращает известный исход или ID сохранённой попытки. */
    public JoinResult join(UUID player, UUID challengeId, UUID idempotencyKey) {
        JoinAttemptResult attempt = registerOrReadAttempt(player, challengeId, idempotencyKey);
        ChallengeJoinOperationEntity operation = attempt.operation();
        if (!attempt.newlyCreated()) {
            return resultOf(operation);
        }

        UUID operationId = operation.getId();
        try {
            resume(operationId, operation.getStatus());
            return status(player, operationId);
        } catch (DataAccessException | TransactionException uncertainCommit) {
            return new JoinResult.Pending(operationId);
        }
    }

    /** Продолжает попытку с сохранённого шага при первом запросе и при восстановлении. */
    public void resume(UUID attemptId, Phase phase) {
        switch (phase) {
            case PENDING_RESERVE -> reservePlayerStakeIfDue(attemptId);
            case RESERVED -> confirmParticipation(attemptId);
            case RELEASING -> releasePlayerStakeIfDue(attemptId);
            case CONFIRMED, FAILED -> {
            }
        }
    }

    private void confirmParticipation(UUID id) {
        boolean releaseRequired = transactions.confirmParticipationOrPrepareRelease(id);
        if (releaseRequired) {
            releasePlayerStakeIfDue(id);
        }
    }

    /** Регистрирует попытку. При сбое регистрации ищет результат по ключу игрока. */
    private JoinAttemptResult registerOrReadAttempt(UUID player, UUID challenge, UUID key) {
        try {
            return transactions.register(player, challenge, key);
        } catch (DataAccessException | TransactionException failure) {
            ChallengeJoinOperationEntity stored = operations.findByUserIdAndIdempotencyKey(player, key)
                .orElseThrow(() -> failure);
            return JoinTransactions.replay(stored, challenge);
        }
    }

    /** Читает результат по идентификатору и владельцу. */
    public JoinResult status(UUID owner, UUID id) {
        ChallengeJoinOperationEntity operation = operations.findByIdAndUserId(id, owner)
            .orElseThrow(OperationNotFoundException::new);
        return resultOf(operation);
    }

    /** Показывает окончательный отказ только после завершения денежных команд. */
    private JoinResult resultOf(ChallengeJoinOperationEntity operation) {
        return switch (operation.getStatus()) {
            case CONFIRMED -> new JoinResult.Joined(operation.getChallengeId());
            case FAILED -> new JoinResult.Rejected(operation.getFailureCode());
            case PENDING_RESERVE, RESERVED, RELEASING -> new JoinResult.Pending(operation.getId());
        };
    }

    /** Запрашивает резерв ставки, когда наступило время попытки, и сохраняет исход Coins. */
    private void reservePlayerStakeIfDue(UUID id) {
        Optional<ChallengeJoinOperationEntity> claimed = transactions.claimRpc(id, PENDING_RESERVE);
        if (claimed.isEmpty()) {
            return;
        }
        ChallengeJoinOperationEntity operation = claimed.get();
        ReserveCoinsForParticipationResponse result;
        try {
            result = coins.reserve(id, operation.getUserId(), operation.getChallengeId(), operation.getAmount());
        } catch (InvalidCoinsResponseException invalid) {
            review(id, PENDING_RESERVE, "invalid_coins_response");
            return;
        } catch (StatusRuntimeException rpc) {
            handleRpcFailure(id, PENDING_RESERVE, rpc);
            return;
        }

        if (result.getOutcome() == ReserveOutcome.RESERVED) {
            transactions.reserved(id, UUID.fromString(result.getHoldId()));
            confirmParticipation(id);
        } else if (result.getOutcome() == ReserveOutcome.INSUFFICIENT_FUNDS) {
            transactions.insufficientFunds(id);
        } else {
            transactions.rejectConflictingReservation(id);
        }
    }

    /** Возвращает резерв по сохранённой команде и завершает отказ после подтверждения Coins. */
    private void releasePlayerStakeIfDue(UUID id) {
        Optional<ChallengeJoinOperationEntity> claimed = transactions.claimRpc(id, RELEASING);
        if (claimed.isEmpty()) {
            return;
        }
        ChallengeJoinOperationEntity operation = claimed.get();
        try {
            coins.release(operation.getReleaseOperationId(), operation.getHoldId(), operation.getChallengeId(),
                ReleaseReason.JOIN_NOT_CONFIRMED);
            transactions.released(id);
        } catch (InvalidCoinsResponseException invalid) {
            review(id, RELEASING, "invalid_coins_response");
        } catch (StatusRuntimeException rpc) {
            handleRpcFailure(id, RELEASING, rpc);
        }
    }

    /** Сохраняет назначенный повтор при временном сбое и отправляет постоянный сбой на сверку. */
    private void handleRpcFailure(UUID id, Phase phase, StatusRuntimeException rpc) {
        if (CoinReservationClient.permanentErrorCode(rpc.getStatus()) != null) {
            review(id, phase, rpc.getStatus().getCode().name());
        }
    }

    /** Останавливает повтор постоянной ошибки и сообщает идентификатор для сверки. */
    private void review(UUID id, Phase phase, String reason) {
        transactions.awaitReview(id, phase);
        log.warn("Join requires reconciliation: operation={}, phase={}, reason={}", id, phase, reason);
    }
}
