package io.github.returnaction.fitness.coins.stake.service;

import io.github.returnaction.fitness.coins.stake.entity.CoinHoldEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationEntity;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationId;
import io.github.returnaction.fitness.coins.stake.entity.CoinStakeOperationKind;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldChallengeMismatchException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotFoundException;
import io.github.returnaction.fitness.coins.stake.exception.StakeHoldNotReleasableException;
import io.github.returnaction.fitness.coins.stake.exception.StakeOperationConflictException;
import io.github.returnaction.fitness.coins.stake.repository.CoinHoldRepository;
import io.github.returnaction.fitness.coins.stake.repository.CoinStakeOperationRepository;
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


/** Возвращает ранее зарезервированную ставку пользователю. */
@Service
@RequiredArgsConstructor
public class StakeReleaseService {

    private final CoinStakeOperationRepository operationRepository;
    private final ObjectMapper objectMapper;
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
        if (reason == null || reason == ReleaseReason.RELEASE_REASON_UNSPECIFIED
            || reason == ReleaseReason.UNRECOGNIZED) {
            throw new IllegalArgumentException("A valid release reason is required");
        }
        byte[] requestHash = releaseRequestHash(holdId, challengeId, reason);
        Optional<ReleaseReservedCoinsResponse> previous = findPreviousReleaseResult(releaseOperationId, requestHash);

        if (previous.isPresent()) {
            return previous.get();
        }

        WalletEntity wallet = lockWalletForHold(holdId);
        // Параллельный возврат мог завершиться, пока мы ждали блокировку кошелька.
        previous = findPreviousReleaseResult(releaseOperationId, requestHash);
        if (previous.isPresent()) {
            return previous.get();
        }

        CoinHoldEntity hold = lockHoldForChallenge(holdId, challengeId);
        Instant now = clock.instant();
        if (!hold.markReleased(now)) {
            throw new StakeHoldNotReleasableException();
        }
        wallet.releaseReserved(hold.getAmount(), now);

        ReleaseReservedCoinsResponse response = releasedResponse(releaseOperationId, holdId);
        saveReleaseResult(releaseOperationId, challengeId, requestHash, response);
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

    private void saveReleaseResult(UUID releaseOperationId, UUID challengeId, byte[] requestHash,
                                   ReleaseReservedCoinsResponse response) {
        if (operationRepository.insertResultIfAbsent(
            CoinStakeOperationKind.RELEASE.name(), releaseOperationId, challengeId,
            requestHash, releaseResultJson(response)) == 0) {
            throw new StakeOperationConflictException();
        }
    }

    /**
     * Собирает ответ для Challenge после успешного возврата ставки.
     */
    private ReleaseReservedCoinsResponse releasedResponse(UUID releaseOperationId, UUID holdId) {
        return ReleaseReservedCoinsResponse.newBuilder()
            .setReleaseOperationId(releaseOperationId.toString())
            .setHoldId(holdId.toString())
            .setOutcome(ReleaseOutcome.RELEASED)
            .build();
    }

    /**
     * Собирает JSON, который Coins сохранит для повторного запроса на возврат.
     */
    private String releaseResultJson(ReleaseReservedCoinsResponse response) {
        ObjectNode result = objectMapper.createObjectNode();
        result.put("releaseOperationId", response.getReleaseOperationId());
        result.put("holdId", response.getHoldId());
        result.put("outcome", response.getOutcome().name());
        return objectMapper.writeValueAsString(result);
    }

    /**
     * Восстанавливает ответ о возврате из сохранённого JSON.
     */
    private ReleaseReservedCoinsResponse readReleaseResult(String json) {
        JsonNode result = objectMapper.readTree(json);
        String outcome = result.required("outcome").asString();

        if (!ReleaseOutcome.RELEASED.name().equals(outcome)) {
            throw new IllegalStateException("Unexpected stored release outcome: " + outcome);
        }

        UUID releaseOperationId = UUID.fromString(result.required("releaseOperationId").asString());
        UUID holdId = UUID.fromString(result.required("holdId").asString());
        return releasedResponse(releaseOperationId, holdId);
    }

    /**
     * Ищет результат предыдущего возврата и проверяет, что параметры команды совпадают.
     */
    private Optional<ReleaseReservedCoinsResponse> findPreviousReleaseResult(UUID releaseOperationId,
                                                                             byte[] requestHash) {
        CoinStakeOperationId key = new CoinStakeOperationId(CoinStakeOperationKind.RELEASE, releaseOperationId);
        Optional<CoinStakeOperationEntity> previous = operationRepository.findById(key);

        if (previous.isEmpty()) {
            return Optional.empty();
        }

        CoinStakeOperationEntity operation = previous.get();
        if (!Arrays.equals(operation.getRequestHash(), requestHash)) {
            throw new StakeOperationConflictException();
        }

        return Optional.of(readReleaseResult(operation.getResult()));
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

    /**
     * Вычисляет хеш параметров возврата, чтобы при повторе команды сверить их с исходными.
     */
    private byte[] releaseRequestHash(UUID holdId, UUID challengeId, ReleaseReason reason) {
        String parameters = holdId + ":" + challengeId + ":" + reason.name();

        try {
            return MessageDigest.getInstance("SHA-256").digest(parameters.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
