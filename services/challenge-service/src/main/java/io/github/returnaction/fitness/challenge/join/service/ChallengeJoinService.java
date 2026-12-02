package io.github.returnaction.fitness.challenge.join.service;

import io.github.returnaction.fitness.challenge.join.dto.JoinedResponse;
import io.github.returnaction.fitness.challenge.join.entity.ChallengeJoinOperationEntity;
import io.github.returnaction.fitness.challenge.join.exception.JoinRejectedException;
import io.github.returnaction.fitness.challenge.join.repository.JoinOperationRepository;
import io.github.returnaction.fitness.challenge.publication.client.coins.CoinReservationClient;
import io.github.returnaction.fitness.challenge.publication.dto.OperationResponse;
import io.github.returnaction.fitness.challenge.publication.exception.InvalidCoinsResponseException;
import io.github.returnaction.fitness.challenge.publication.exception.OperationNotFoundException;
import io.github.returnaction.fitness.challenge.shared.web.error.ApiErrorResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

import static io.github.returnaction.fitness.challenge.join.entity.ChallengeJoinOperationEntity.Phase.*;

/** Доводит сохранённую попытку до решения, вызывая Coins вне транзакций Challenge. */
@Service
@Slf4j
@RequiredArgsConstructor
public class ChallengeJoinService {
    private final JoinTransactions transactions;
    private final JoinOperationRepository operations;
    private final CoinReservationClient coins;

    /** Регистрирует запрос и возвращает известный исход или ID сохранённой попытки. */
    public OperationResponse<JoinedResponse> join(UUID player, UUID challenge, UUID key, String requestId) {
        JoinTransactions.Registration registered;
        try {
            registered = transactions.register(player, challenge, key);
        } catch (DataAccessException | TransactionException failure) {
            Optional<ChallengeJoinOperationEntity> stored = operations.findByUserIdAndIdempotencyKey(player, key);
            if (stored.isEmpty()) {
                throw failure;
            }
            registered = JoinTransactions.replay(stored.get(), challenge);
        }
        ChallengeJoinOperationEntity operation = registered.operation();
        if (registered.created()) {
            try {
                resume(operation.getId());
                return status(player, operation.getId(), requestId);
            } catch (DataAccessException | TransactionException uncertainCommit) {
                return new OperationResponse<>(operation.getId(), "PENDING", null, null);
            }
        }
        return response(operation, requestId);
    }

    /** Читает результат по идентификатору и владельцу. */
    public OperationResponse<JoinedResponse> status(UUID owner, UUID id, String requestId) {
        return response(operations.findByIdAndUserId(id, owner).orElseThrow(OperationNotFoundException::new), requestId);
    }

    /** Показывает окончательный отказ только после завершения денежных команд. */
    private OperationResponse<JoinedResponse> response(ChallengeJoinOperationEntity operation, String requestId) {
        UUID id = operation.getId();
        return switch (operation.getStatus()) {
            case CONFIRMED -> new OperationResponse<>(id, "SUCCEEDED", JoinedResponse.from(operation.getChallengeId()), null);
            case FAILED -> {
                String code = operation.getFailureCode();
                yield new OperationResponse<>(id, "FAILED", null,
                    new ApiErrorResponse.Error(code, JoinRejectedException.description(code), List.of(), requestId));
            }
            default -> new OperationResponse<>(id, "PENDING", null, null);
        };
    }

    /** Продолжает только зафиксированные шаги, в том числе после неизвестного результата COMMIT. */
    private void resume(UUID id) {
        transactions.claimRpc(id, PENDING_RESERVE).ifPresent(operation -> callCoins(operation, PENDING_RESERVE));
        transactions.decide(id);
        transactions.claimRpc(id, RELEASING).ifPresent(operation -> callCoins(operation, RELEASING));
    }

    /** Отправляет сохранённую команду и учитывает результат для ожидаемой фазы. */
    private void callCoins(ChallengeJoinOperationEntity operation, ChallengeJoinOperationEntity.Phase phase) {
        UUID id = operation.getId();
        try {
            if (phase == RELEASING) {
                coins.release(operation.getReleaseOperationId(), operation.getHoldId(), operation.getChallengeId(),
                    ReleaseReason.JOIN_NOT_CONFIRMED);
                transactions.released(id);
                return;
            }
            ReserveCoinsForParticipationResponse result = coins.reserve(id, operation.getUserId(), operation.getChallengeId(), operation.getAmount());
            switch (result.getOutcome()) {
                case RESERVED -> transactions.reserved(id, UUID.fromString(result.getHoldId()));
                case INSUFFICIENT_FUNDS -> transactions.insufficientFunds(id);
                case ACTIVE_HOLD_EXISTS -> transactions.rejectConflictingReservation(id);
                default -> review(id, phase, "invalid_coins_response");
            }
        } catch (InvalidCoinsResponseException invalid) {
            review(id, phase, "invalid_coins_response");
        } catch (StatusRuntimeException rpc) {
            switch (rpc.getStatus().getCode()) {
                case UNAVAILABLE, DEADLINE_EXCEEDED, INTERNAL, UNKNOWN, CANCELLED, ABORTED, RESOURCE_EXHAUSTED -> {
                    // Повтор уже назначен до вызова Coins.
                }
                default -> review(id, phase, rpc.getStatus().getCode().name());
            }
        }
    }

    /** Останавливает повтор постоянной ошибки и сообщает идентификатор для сверки. */
    private void review(UUID id, ChallengeJoinOperationEntity.Phase phase, String reason) {
        transactions.awaitReview(id, phase);
        log.warn("Join requires reconciliation: operation={}, phase={}, reason={}", id, phase, reason);
    }

    /** После перезапуска подбирает операции с наступившим временем продолжения. */
    @Scheduled(cron = "${challenge.recovery.cron}")
    public void recover() {
        for (UUID id : operations.dueOperations()) {
            try {
                resume(id);
            } catch (RuntimeException failure) {
                log.warn("Join recovery failed: operation={}, type={}", id, failure.getClass().getSimpleName());
            }
        }
    }
}
