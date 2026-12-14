package io.github.returnaction.fitness.coins.stake.service;

import io.github.returnaction.fitness.coins.stake.entity.CoinHoldEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationId;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationKind;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldChallengeMismatchException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotFoundException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotReleasableException;
import io.github.returnaction.fitness.coins.stake.repository.CoinHoldRepository;
import io.github.returnaction.fitness.coins.wallet.entity.LedgerEntryEntity;
import io.github.returnaction.fitness.coins.wallet.entity.LedgerEntryType;
import io.github.returnaction.fitness.coins.wallet.entity.WalletEntity;
import io.github.returnaction.fitness.coins.wallet.exception.WalletInvariantViolationException;
import io.github.returnaction.fitness.coins.wallet.repository.LedgerEntryRepository;
import io.github.returnaction.fitness.coins.wallet.repository.WalletRepository;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseOutcome;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReason;
import io.github.returnaction.fitness.contracts.coins.challenge.reservations.v1.ReleaseReservedCoinsResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Возвращает ранее зарезервированную ставку пользователю. */
@Service
@RequiredArgsConstructor
public class StakeReleaseService {

    private final StakeOperationService stakeOperationService;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final CoinHoldRepository holdRepository;
    private final WalletRepository walletRepository;
    private final Clock clock;

    /**
     * Возвращает монеты из указанного резерва в доступный баланс пользователя.
     * При повторе команды с теми же параметрами возвращает сохранённый ответ.
     *
     * @param releaseOperationId ID команды возврата
     * @param holdId ID резерва, полученный при резервировании
     * @param challengeId ID челленджа, которому принадлежит резерв
     * @param reason причина возврата
     * @return подтверждение возврата с ID команды и резерва
     */
    @Transactional
    public ReleaseReservedCoinsResponse release(UUID releaseOperationId,
                                                UUID holdId,
                                                UUID challengeId,
                                                ReleaseReason reason) {
        CoinStakeOperationId operationId = new CoinStakeOperationId(CoinStakeOperationKind.RELEASE, releaseOperationId);
        byte[] requestHash = stakeOperationService.requestHash(holdId + ":" + challengeId + ":" + reason.name());
        Optional<JsonNode> previous = stakeOperationService.findResult(operationId, requestHash);
        if (previous.isPresent()) {
            return readReleaseResult(previous.get());
        }

        WalletEntity wallet = lockWalletForHold(holdId);
        // Параллельный возврат мог завершиться, пока мы ждали блокировку кошелька.
        previous = stakeOperationService.findResult(operationId, requestHash);
        if (previous.isPresent()) {
            return readReleaseResult(previous.get());
        }

        CoinHoldEntity hold = lockHoldForChallenge(holdId, challengeId);
        Instant now = clock.instant();
        if (!hold.markReleased(now)) {
            throw new StakeHoldNotReleasableException();
        }
        wallet.releaseReserved(hold.getAmount(), now);

        ReleaseReservedCoinsResponse response = releasedResponse(releaseOperationId.toString(), holdId.toString());
        stakeOperationService.saveRelease(operationId, challengeId, requestHash, response);
        recordStakeRelease(hold, releaseOperationId, now);
        return response;
    }

    private WalletEntity lockWalletForHold(UUID holdId) {
        UUID userId = holdRepository.findUserIdById(holdId).orElseThrow(StakeHoldNotFoundException::new);

        return walletRepository.findByIdForUpdate(userId)
            .orElseThrow(WalletInvariantViolationException::new);
    }

    private CoinHoldEntity lockHoldForChallenge(UUID holdId, UUID challengeId) {
        CoinHoldEntity hold = holdRepository.findByIdForUpdate(holdId)
            .orElseThrow(StakeHoldNotFoundException::new);

        if (!hold.getChallengeId().equals(challengeId)) {
            throw new StakeHoldChallengeMismatchException();
        }

        return hold;
    }

    /** Собирает подтверждение возврата для Challenge. */
    private ReleaseReservedCoinsResponse releasedResponse(String releaseOperationId, String holdId) {
        return ReleaseReservedCoinsResponse.newBuilder()
            .setReleaseOperationId(releaseOperationId)
            .setHoldId(holdId)
            .setOutcome(ReleaseOutcome.RELEASED)
            .build();
    }

    /** Восстанавливает подтверждение первой команды без повторного зачисления монет. */
    private ReleaseReservedCoinsResponse readReleaseResult(JsonNode result) {
        String outcome = result.required("outcome").asString();
        if (!ReleaseOutcome.RELEASED.name().equals(outcome)) {
            throw new IllegalStateException("Unexpected stored release outcome: " + outcome);
        }
        return releasedResponse(result.required("releaseOperationId").asString(), result.required("holdId").asString());
    }

    /**
     * Записывает в журнал возврат ставки из резерва в доступный баланс.
     */
    private void recordStakeRelease(CoinHoldEntity hold, UUID releaseOperationId, Instant now) {
        long amount = hold.getAmount();
        LedgerEntryEntity entry = new LedgerEntryEntity(
            UUID.randomUUID(),
            hold.getUserId(),
            releaseOperationId,
            0,
            LedgerEntryType.CHALLENGE_STAKE_RELEASE,
            amount,
            -amount,
            hold.getChallengeId(),
            null,
            now);

        ledgerEntryRepository.save(entry);
    }
}
