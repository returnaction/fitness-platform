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
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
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
    private final StakeReleaseService releaseService;

    /** Передаёт команду возврата в сервис возврата ставки. */
    public ReleaseReservedCoinsResponse release(UUID releaseOperationId, UUID holdId,
                                                UUID challengeId, ReleaseReason reason) {
        return releaseService.release(releaseOperationId, holdId, challengeId, reason);
    }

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
        /// Шаг 1. Проверяем сумму. Ставка должна быть больше нуля.
        if (amount <= 0) throw new IllegalArgumentException("amount must be positive");

        /// Шаг 2. Ищем ответ по ID команды. По отпечатку сверяем пользователя, челлендж и сумму ставки.
        byte[] requestHash = reserveRequestHash(userId, challengeId, amount);
        Optional<ReserveCoinsForParticipationResponse> previous = findPreviousReserveResult(joinOperationId, requestHash);
        if (previous.isPresent()) {
            return previous.get();
        }

        /// Шаг 3. Блокируем набор ставок. Если набора ещё нет, пробуем создать его и запоминаем, создали ли его мы.
        Optional<CoinStakeSetEntity> stakeSet = stakeSetRepository.findByChallengeIdForUpdate(challengeId);
        boolean createdOpenSet = false;
        if (stakeSet.isEmpty()) {
            createdOpenSet = stakeSetRepository.insertOpenIfAbsent(challengeId) == 1;
            stakeSet = stakeSetRepository.findByChallengeIdForUpdate(challengeId);
        }

        /// Шаг 4. Если набор закрыт, возвращаем уже сохранённый ответ для повтора, а новую ставку отклоняем.
        if (stakeSet.orElseThrow().getState() != CoinStakeSetState.OPEN) {
            return findPreviousReserveResult(joinOperationId, requestHash)
                .orElseThrow(StakeSetClosedException::new);
        }

        /// Шаг 5. Блокируем кошелёк, чтобы два запроса не потратили одни и те же монеты.
        WalletEntity walletEntity = walletRepository.findByIdForUpdate(userId)
            .orElseThrow(WalletInvariantViolationException::new);

        /// Шаг 6. Пока мы ждали блокировку, другой запрос мог выполнить команду. В этом случае убираем созданный нами набор и возвращаем прежний ответ.
        previous = findPreviousReserveResult(joinOperationId, requestHash);
        if (previous.isPresent()) {
            if (createdOpenSet) {
                stakeSetRepository.delete(stakeSet.orElseThrow());
            }
            return previous.get();
        }

        /// Шаг 7. Проверяем, есть ли активная ставка. Если её нет, пробуем перевести монеты в резерв. При успехе назначаем ID резерва.
        Instant now = clock.instant();
        ReserveCoinsForParticipationResponse response;
        if (holdRepository.existsActiveHold(challengeId, userId)) {
            response = rejectedResponse(joinOperationId, ReserveOutcome.ACTIVE_HOLD_EXISTS);
        } else if (!walletEntity.tryReserve(amount, now)) {
            response = rejectedResponse(joinOperationId, ReserveOutcome.INSUFFICIENT_FUNDS);
        } else {
            response = reservedResponse(joinOperationId, UUID.randomUUID());
        }

        /// Шаг 8. Сохраняем ответ для повтора. Если другой запрос уже занял этот ID команды, исключение откатит наши изменения.
        if (operationRepository.insertResultIfAbsent(
            CoinStakeOperationKind.RESERVE.name(), joinOperationId, challengeId,
            requestHash, reserveResultJson(response)) == 0) {
            throw new StakeOperationConflictException();
        }
        /// Шаг 9. При успехе записываем резерв и движение монет. При отказе убираем набор, если его создала эта транзакция.
        if (response.hasHoldId()) {
            createActiveHold(UUID.fromString(response.getHoldId()), userId, challengeId, joinOperationId, amount, now);
        } else if (createdOpenSet) {
            stakeSetRepository.delete(stakeSet.orElseThrow());
        }
        /// Шаг 10. Возвращаем результат. При успешном завершении транзакции все изменения сохранятся вместе.
        return response;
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
