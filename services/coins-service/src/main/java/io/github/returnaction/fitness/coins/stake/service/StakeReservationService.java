package io.github.returnaction.fitness.coins.stake.service;

import io.github.returnaction.fitness.coins.stake.entity.CoinHoldEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationId;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationKind;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeSetEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeSetState;
import io.github.returnaction.fitness.coins.stake.exception.StakeSetClosedException;
import io.github.returnaction.fitness.coins.stake.repository.CoinHoldRepository;
import io.github.returnaction.fitness.coins.stake.repository.CoinStakeSetRepository;
import io.github.returnaction.fitness.coins.wallet.entity.LedgerEntryEntity;
import io.github.returnaction.fitness.coins.wallet.entity.LedgerEntryType;
import io.github.returnaction.fitness.coins.wallet.entity.WalletEntity;
import io.github.returnaction.fitness.coins.wallet.exception.WalletInvariantViolationException;
import io.github.returnaction.fitness.coins.wallet.repository.LedgerEntryRepository;
import io.github.returnaction.fitness.coins.wallet.repository.WalletRepository;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveCoinsForParticipationResponse;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReserveOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Резервирует монеты пользователя для участия в челлендже.
 * Например, если у пользователя 30 доступных монет и ставка равна 10,
 * после успешного резерва останется 20 доступных монет, а 10 будут в резерве.
 *
 * <p>Каждый запрос приходит с ID команды. Если Coins уже выполнил эту команду
 * с теми же параметрами, сервис возвращает сохранённый ответ. Второй раз
 * монеты в резерв не переводятся. Если под тем же ID пришла другая сумма,
 * другой пользователь или другой челлендж, сервис сообщает о конфликте.
 *
 * <p>Для новой команды сервис проверяет, открыт ли приём ставок,
 * есть ли у пользователя активная ставка в этом челлендже и хватает ли монет.
 * При успехе он меняет баланс кошелька, сохраняет резерв, записывает движение
 * монет в журнал и возвращает ID резерва. Первая успешная ставка также
 * создаёт открытый набор ставок для челленджа.
 *
 * <p>Если монет не хватает или у пользователя уже есть активная ставка,
 * сервис сохраняет причину отказа. Баланс пользователя остаётся прежним.
 *
 * <p>Все изменения записываются в одной транзакции. Если, например,
 * не удалось записать движение монет в журнал, откатывается и изменение баланса.
 */
@Service
@RequiredArgsConstructor
public class StakeReservationService {

    private final StakeOperationService stakeOperationService;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final CoinHoldRepository holdRepository;
    private final CoinStakeSetRepository stakeSetRepository;
    private final WalletRepository walletRepository;
    private final Clock clock;

    /**
     * Резервирует монеты пользователя для участия в челлендже.
     * При повторе команды с теми же параметрами возвращает сохранённый ответ.
     *
     * @param joinOperationId ID команды резервирования
     * @param userId ID владельца кошелька
     * @param challengeId ID челленджа
     * @param amount сумма ставки, больше нуля
     * @return результат резервирования и ID резерва при успехе
     */
    @Transactional
    public ReserveCoinsForParticipationResponse reserve(UUID joinOperationId,
                                                        UUID userId,
                                                        UUID challengeId,
                                                        long amount) {
        CoinStakeOperationId operationId = new CoinStakeOperationId(CoinStakeOperationKind.RESERVE, joinOperationId);
        byte[] requestHash = stakeOperationService.requestHash(userId + ":" + challengeId + ":" + amount);
        Optional<JsonNode> previous = stakeOperationService.findResult(operationId, requestHash);
        if (previous.isPresent()) {
            return readReserveResult(previous.get());
        }

        Optional<CoinStakeSetEntity> stakeSet = stakeSetRepository.findByChallengeIdForUpdate(challengeId);
        boolean createdOpenSet = false;
        if (stakeSet.isEmpty()) {
            createdOpenSet = stakeSetRepository.insertOpenIfAbsent(challengeId) == 1;
            stakeSet = stakeSetRepository.findByChallengeIdForUpdate(challengeId);
        }

        CoinStakeSetEntity lockedSet = stakeSet.orElseThrow();
        if (lockedSet.getState() != CoinStakeSetState.OPEN) {
            return stakeOperationService.findResult(operationId, requestHash)
                .map(this::readReserveResult)
                .orElseThrow(StakeSetClosedException::new);
        }

        WalletEntity wallet = walletRepository.findByIdForUpdate(userId)
            .orElseThrow(WalletInvariantViolationException::new);

        // Пока ждали блокировку, другая транзакция могла сохранить ответ на эту команду.
        previous = stakeOperationService.findResult(operationId, requestHash);
        if (previous.isPresent()) {
            if (createdOpenSet) {
                stakeSetRepository.delete(lockedSet);
            }
            return readReserveResult(previous.get());
        }

        Instant now = clock.instant();
        ReserveOutcome outcome = reserveFromWallet(wallet, challengeId, amount, now);
        if (outcome == ReserveOutcome.RESERVED) {
            UUID holdId = UUID.randomUUID();
            ReserveCoinsForParticipationResponse response = reservedResponse(joinOperationId.toString(), holdId.toString());
            stakeOperationService.saveReservation(operationId, challengeId, requestHash, response);
            createActiveHold(holdId, userId, challengeId, joinOperationId, amount, now);
            return response;
        }

        ReserveCoinsForParticipationResponse response = rejectedResponse(joinOperationId.toString(), outcome);
        stakeOperationService.saveReservation(operationId, challengeId, requestHash, response);
        if (createdOpenSet) {
            stakeSetRepository.delete(lockedSet);
        }
        return response;
    }

    /** Переносит ставку в резерв, если у игрока ещё нет ставки в турнире и хватает монет. */
    private ReserveOutcome reserveFromWallet(WalletEntity wallet, UUID challengeId, long amount, Instant now) {
        if (holdRepository.existsActiveHold(challengeId, wallet.getUserId())) {
            return ReserveOutcome.ACTIVE_HOLD_EXISTS;
        }
        return wallet.tryReserve(amount, now) ? ReserveOutcome.RESERVED : ReserveOutcome.INSUFFICIENT_FUNDS;
    }

    private void recordStakeLock(CoinHoldEntity hold) {
        LedgerEntryEntity entry = new LedgerEntryEntity(
            UUID.randomUUID(),
            hold.getUserId(),
            hold.getJoinOperationId(),
            0,
            LedgerEntryType.CHALLENGE_STAKE_LOCK,
            -hold.getAmount(),
            hold.getAmount(),
            hold.getChallengeId(),
            null,
            hold.getCreatedAt());

        ledgerEntryRepository.save(entry);
    }

    private ReserveCoinsForParticipationResponse reservedResponse(String joinOperationId, String holdId) {
        return ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(joinOperationId)
            .setOutcome(ReserveOutcome.RESERVED)
            .setHoldId(holdId)
            .build();
    }

    private ReserveCoinsForParticipationResponse rejectedResponse(String joinOperationId, ReserveOutcome outcome) {
        return ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(joinOperationId)
            .setOutcome(outcome)
            .build();
    }

    /** Восстанавливает результат первой попытки, включая причину отказа или ID резерва. */
    private ReserveCoinsForParticipationResponse readReserveResult(JsonNode result) {
        String joinOperationId = result.required("joinOperationId").asString();
        ReserveOutcome outcome = ReserveOutcome.valueOf(result.required("outcome").asString());
        if (outcome == ReserveOutcome.RESERVED) {
            return reservedResponse(joinOperationId, result.required("holdId").asString());
        }
        if (outcome != ReserveOutcome.INSUFFICIENT_FUNDS && outcome != ReserveOutcome.ACTIVE_HOLD_EXISTS) {
            throw new IllegalStateException("Unexpected stored reserve outcome: " + outcome);
        }
        return rejectedResponse(joinOperationId, outcome);
    }

    private void createActiveHold(UUID holdId, UUID userId, UUID challengeId,
                                  UUID joinOperationId, long amount, Instant now) {
        CoinHoldEntity hold = new CoinHoldEntity(holdId, userId, challengeId, joinOperationId, amount, now);

        holdRepository.save(hold);
        recordStakeLock(hold);
    }
}
