package io.github.returnaction.fitness.coins.stake.service;

import io.github.returnaction.fitness.coins.stake.entity.CoinHoldEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationId;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationKind;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeSetEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeSetState;
import io.github.returnaction.fitness.coins.stake.exception.StakeOperationConflictException;
import io.github.returnaction.fitness.coins.stake.exception.StakeSetClosedException;
import io.github.returnaction.fitness.coins.stake.repository.CoinHoldRepository;
import io.github.returnaction.fitness.coins.stake.repository.CoinStakeOperationRepository;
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
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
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

    private final CoinStakeOperationRepository operationRepository;
    private final ObjectMapper objectMapper;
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
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }

        byte[] requestHash = reserveRequestHash(userId, challengeId, amount);
        Optional<ReserveCoinsForParticipationResponse> previous = findPreviousReserveResult(joinOperationId, requestHash);
        if (previous.isPresent()) {
            return previous.get();
        }

        Optional<CoinStakeSetEntity> stakeSet = stakeSetRepository.findByChallengeIdForUpdate(challengeId);
        boolean createdOpenSet = false;
        if (stakeSet.isEmpty()) {
            createdOpenSet = stakeSetRepository.insertOpenIfAbsent(challengeId) == 1;
            stakeSet = stakeSetRepository.findByChallengeIdForUpdate(challengeId);
        }

        if (stakeSet.orElseThrow().getState() != CoinStakeSetState.OPEN) {
            return findPreviousReserveResult(joinOperationId, requestHash)
                .orElseThrow(StakeSetClosedException::new);
        }

        WalletEntity wallet = walletRepository.findByIdForUpdate(userId)
            .orElseThrow(WalletInvariantViolationException::new);

        // Пока ждали блокировку, другая транзакция могла сохранить ответ на эту команду.
        previous = findPreviousReserveResult(joinOperationId, requestHash);
        if (previous.isPresent()) {
            if (createdOpenSet) {
                stakeSetRepository.delete(stakeSet.orElseThrow());
            }
            return previous.get();
        }

        Instant now = clock.instant();
        ReserveCoinsForParticipationResponse response = reserveFromWallet(joinOperationId, wallet, challengeId, amount, now);
        saveReserveResult(joinOperationId, challengeId, requestHash, response);
        if (response.hasHoldId()) {
            createActiveHold(UUID.fromString(response.getHoldId()), userId, challengeId, joinOperationId, amount, now);
        } else if (createdOpenSet) {
            stakeSetRepository.delete(stakeSet.orElseThrow());
        }
        return response;
    }

    private ReserveCoinsForParticipationResponse reserveFromWallet(UUID joinOperationId, WalletEntity wallet,
                                                                   UUID challengeId, long amount, Instant now) {
        if (holdRepository.existsActiveHold(challengeId, wallet.getUserId())) {
            return rejectedResponse(joinOperationId, ReserveOutcome.ACTIVE_HOLD_EXISTS);
        }
        if (!wallet.tryReserve(amount, now)) {
            return rejectedResponse(joinOperationId, ReserveOutcome.INSUFFICIENT_FUNDS);
        }
        return reservedResponse(joinOperationId, UUID.randomUUID());
    }

    private void saveReserveResult(UUID joinOperationId, UUID challengeId, byte[] requestHash,
                                   ReserveCoinsForParticipationResponse response) {
        if (operationRepository.insertResultIfAbsent(
            CoinStakeOperationKind.RESERVE.name(), joinOperationId, challengeId,
            requestHash, reserveResultJson(response)) == 0) {
            throw new StakeOperationConflictException();
        }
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

    private Optional<ReserveCoinsForParticipationResponse> findPreviousReserveResult(UUID joinOperationId,
                                                                                     byte[] requestHash) {
        CoinStakeOperationId key = new CoinStakeOperationId(CoinStakeOperationKind.RESERVE, joinOperationId);
        Optional<CoinStakeOperationEntity> previous = operationRepository.findById(key);

        if (previous.isEmpty()) {
            return Optional.empty();
        }

        CoinStakeOperationEntity operation = previous.get();
        if (!Arrays.equals(operation.getRequestHash(), requestHash)) {
            throw new StakeOperationConflictException();
        }

        return Optional.of(readReserveResult(operation.getResult()));
    }

    private ReserveCoinsForParticipationResponse reservedResponse(UUID joinOperationId, UUID holdId) {
        return ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(joinOperationId.toString())
            .setOutcome(ReserveOutcome.RESERVED)
            .setHoldId(holdId.toString())
            .build();
    }

    private ReserveCoinsForParticipationResponse rejectedResponse(UUID joinOperationId, ReserveOutcome outcome) {
        if (outcome != ReserveOutcome.INSUFFICIENT_FUNDS && outcome != ReserveOutcome.ACTIVE_HOLD_EXISTS) {
            throw new IllegalArgumentException("Expected a reservation rejection outcome");
        }

        return ReserveCoinsForParticipationResponse.newBuilder()
            .setJoinOperationId(joinOperationId.toString())
            .setOutcome(outcome)
            .build();
    }

    private String reserveResultJson(ReserveCoinsForParticipationResponse response) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("joinOperationId", response.getJoinOperationId());
        result.put("outcome", response.getOutcome().name());

        if (response.hasHoldId()) {
            result.put("holdId", response.getHoldId());
        }
        return objectMapper.writeValueAsString(result);
    }

    private ReserveCoinsForParticipationResponse readReserveResult(String json) {
        JsonNode result = objectMapper.readTree(json);

        UUID joinOperationId = UUID.fromString(result.required("joinOperationId").asString());
        ReserveOutcome outcome = ReserveOutcome.valueOf(result.required("outcome").asString());

        if (outcome == ReserveOutcome.RESERVED) {
            UUID holdId = UUID.fromString(result.required("holdId").asString());
            return reservedResponse(joinOperationId, holdId);
        }

        return rejectedResponse(joinOperationId, outcome);
    }

    private void createActiveHold(UUID holdId, UUID userId, UUID challengeId,
                                  UUID joinOperationId, long amount, Instant now) {
        var hold = new CoinHoldEntity(holdId, userId, challengeId, joinOperationId, amount, now);

        holdRepository.save(hold);
        recordStakeLock(hold);
    }

    private byte[] reserveRequestHash(UUID userId, UUID challengeId, long amount) {
        String parameters = userId + ":" + challengeId + ":" + amount;

        try {
            return MessageDigest.getInstance("SHA-256").digest(parameters.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

}
